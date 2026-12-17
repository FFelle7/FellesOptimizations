package dev.felle.optimizations.render.gpu;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.systems.ScissorState;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import dev.felle.optimizations.compat.IrisCompat;
import dev.felle.optimizations.core.ExperimentalFlags;
import dev.felle.optimizations.mixin.render.gpumodel.ModelPartGpuAccessor;
import dev.felle.optimizations.render.RenderTypeInfo;
import dev.felle.optimizations.render.TextureOpacity;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.Model;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.model.object.equipment.ShieldModel;
import net.minecraft.client.renderer.Sheets;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.oit.OitStage;
import net.minecraft.client.renderer.rendertype.PreparedRenderType;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.texture.UvMapping;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Persistent GPU-resident instanced entity/armor model renderer (XG-5 / H1).
 *
 * <p>Replaces per-frame CPU cuboid vertex transformation ({@code ModelPart.Cube.compile} / Sodium
 * {@code EntityVertex.write}) for eligible ordinary models (armor, solid/cutout/classic-translucent players & mobs)
 * with static per-{@link ModelPart} GPU vertex buffers and one 100-byte per-part instance record uploaded via a
 * bounded 3-slot {@link FencedInstanceRing}. Bucketed by {@code (RenderType, ModelPart)} so identical armor/body parts
 * across a player crowd execute in single instanced draw calls.
 */
public final class GpuInstancedModelRenderer implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger("FellesOptimizationsGpuModels");

    public static final int RING_SLOTS = 12;
    public static final long MAX_BYTES_PER_SLOT = 16L * 1024L * 1024L;
    public static final int MAX_INSTANCES_PER_FRAME = (int) (MAX_BYTES_PER_SLOT / InstancedEntityPipeline.ENTITY_INSTANCE_STRIDE);

    /** Why model submits stayed on the original path; counted in submits, not groups. */
    public enum Fallback {
        ORDERED_SOLID, TRANSLUCENT_NOT_BINARY, OTHER_PHASE, PASS_BLOCKED, CAPACITY, UNSUPPORTED_SUBMIT, RING_BUSY, LAYERED_SHIELD
    }

    public static final class DrawSlice {
        final RenderType renderType;
        final RenderPipeline basePipeline;
        final GpuModelPartMeshCache.MeshEntry mesh;
        final int instanceOffsetBytes;
        final int instanceCount;

        DrawSlice(RenderType renderType, RenderPipeline basePipeline, GpuModelPartMeshCache.MeshEntry mesh,
                  int instanceOffsetBytes, int instanceCount) {
            this.renderType = renderType;
            this.basePipeline = basePipeline;
            this.mesh = mesh;
            this.instanceOffsetBytes = instanceOffsetBytes;
            this.instanceCount = instanceCount;
        }
    }

    public static final class PreparedBatch {
        final long frameId;
        final List<DrawSlice> slices;
        final int totalInstances;
        final long baseGeneration;
        final long meshGeneration;
        private boolean attempted;

        PreparedBatch(long frameId, List<DrawSlice> slices, int totalInstances) {
            this(frameId, slices, totalInstances, 0L);
        }

        PreparedBatch(long frameId, List<DrawSlice> slices, int totalInstances, long generation) {
            this.baseGeneration = generation;
            this.meshGeneration = slices.isEmpty() ? 0L : slices.getFirst().mesh.generation;
            this.frameId = frameId;
            this.slices = slices;
            this.totalInstances = totalInstances;
        }
    }

    public static final class GroupPlan {
        private final PreparedBatch gpuBatch;
        private final List<ModelFeatureRenderer.Submit<?>> vanillaRemainder;

        GroupPlan(PreparedBatch gpuBatch, List<ModelFeatureRenderer.Submit<?>> vanillaRemainder) {
            this.gpuBatch = gpuBatch;
            this.vanillaRemainder = vanillaRemainder;
        }

        public PreparedBatch gpuBatch() { return gpuBatch; }
        public List<ModelFeatureRenderer.Submit<?>> vanillaRemainder() { return vanillaRemainder; }
    }

    private static final class PartInstance {
        PartInstance next;
        GpuModelPartMeshCache.MeshEntry mesh;
        final PoseStack.Pose pose = new PoseStack().last();
        int abgrColor;
        int overlayCoords;
        int lightCoords;
        float uOffset, vOffset, uScale, vScale;
    }

    private static final class PartBucket {
        final GpuModelPartMeshCache.MeshEntry mesh;
        // A part is acquired at most once in a successful group. Thread its references
        // in submission order, avoiding a capacity-16 object array for each mesh.
        PartInstance first, last;
        int count;

        void append(PartInstance part) {
            part.next = null;
            if (last == null) first = part;
            else last.next = part;
            last = part;
            count++;
        }

        PartBucket(GpuModelPartMeshCache.MeshEntry mesh) {
            this.mesh = mesh;
        }
    }

    private static final class RenderTypeBucket {
        final RenderType renderType;
        final RenderPipeline basePipeline;
        boolean overlayPass;
        final IdentityHashMap<GpuModelPartMeshCache.MeshEntry, PartBucket> parts = new IdentityHashMap<>(16);
        final ArrayList<PartBucket> partOrder = new ArrayList<>(16);

        RenderTypeBucket(RenderType renderType, RenderPipeline basePipeline, boolean overlayPass) {
            this.renderType = renderType;
            this.basePipeline = basePipeline;
            this.overlayPass = overlayPass;
        }
    }

    // Switches that apply to every lane. Declared before the instances so their initializers have run.
    private static final boolean BASE_INSTANCE = Boolean.getBoolean("fellesopt.modelBaseInstance");
    private static boolean runtimeActive = true;
    private static boolean reloading;
    private static boolean gpuTimestampsEnabled = Boolean.getBoolean("fellesopt.gpuTimestamps");

    private static final GpuInstancedModelRenderer INSTANCE = new GpuInstancedModelRenderer(GpuLane.MAIN, null);
    private static final GpuInstancedModelRenderer SUN_SHADOW = new GpuInstancedModelRenderer(GpuLane.SUN_SHADOW, INSTANCE);
    private static final GpuInstancedModelRenderer REFLECTION = new GpuInstancedModelRenderer(GpuLane.REFLECTION, INSTANCE);

    /** The main lane; it also owns the shared mesh cache. */
    public static GpuInstancedModelRenderer instance() { return INSTANCE; }

    public static GpuInstancedModelRenderer forLane(GpuLane lane) {
        return switch (lane) {
            case MAIN -> INSTANCE;
            case SUN_SHADOW -> SUN_SHADOW;
            case REFLECTION -> REFLECTION;
        };
    }

    private final GpuLane lane;
    private final FencedInstanceRing ring;
    private final int maxInstancesPerFrame;
    private final ModelBaseInstance baseTrial;
    private long baseGeneration;
    private boolean usesBase;
    private GpuBufferSlice frameView;
    private final GpuModelPartMeshCache meshCache;
    private final GpuTimestampProfiler gpuProfiler = new GpuTimestampProfiler();

    private final PoseStack scratchPose = new PoseStack();
    private final ArrayList<PartInstance> instancePool = new ArrayList<>(4096);
    private int poolCursor;
    private final ArrayList<PartInstance> submitScratch = new ArrayList<>(32);

    // Per-group bucketing by RenderType -> ModelPart
    private final HashMap<RenderType, RenderTypeBucket> rtBuckets = new HashMap<>(64);
    private final ArrayList<RenderTypeBucket> rtOrder = new ArrayList<>(64);
    private final HashMap<RenderType, PreparedRenderType> framePreparedTypes = new HashMap<>(64);

    private ByteBuffer cpuStaging = ByteBuffer.allocateDirect(256 * 1024).order(ByteOrder.nativeOrder());

    private long currentFrameId;
    private int frameInstanceCount;
    private FencedInstanceRing.Slot activeSlot;
    private boolean frameActive;
    private boolean frameUploaded;
    private boolean frameDrewAny;
    private boolean disabledByError;

    // Counters
    private long linkedBuckets, untouchedGroups;
    public long linkedBuckets() { return linkedBuckets; }
    public long layeredShieldFallback() { return fallbackSubmitsByReason[Fallback.LAYERED_SHIELD.ordinal()]; }
    public long untouchedGroups() { return untouchedGroups; }
    private long framesAttempted;
    private long framesUsed;
    private long groupsAdmitted;
    private long groupsFallback;
    private long submitsAdmitted;
    private long submitsFallback;
    private long partInstancesEmitted;
    private long quadsEliminated;
    private long verticesEliminated;
    private long expandedBytesAvoided;
    private long instanceBytesUploaded;
    private long drawCalls;
    private final long[] fallbackSubmitsByReason = new long[Fallback.values().length];
    private final FallbackTally unsupportedKinds = new FallbackTally(32);

    private GpuInstancedModelRenderer(GpuLane lane, GpuInstancedModelRenderer geometryOwner) {
        this.lane = lane;
        this.baseTrial = BASE_INSTANCE && lane == GpuLane.MAIN ? new ModelBaseInstance() : null;
        int slots = dev.felle.optimizations.core.HardwareCapabilityProfile.recommendedRingSlotsForSystem(6);
        long maxSlotBytes = dev.felle.optimizations.core.HardwareCapabilityProfile.recommendedMaxSlotBytesForSystem(MAX_BYTES_PER_SLOT);
        this.ring = new FencedInstanceRing(lane == GpuLane.MAIN ? "fellesopt-model-inst" : "fellesopt-model-inst-" + lane.name().toLowerCase(Locale.ROOT),
            slots, maxSlotBytes);
        this.maxInstancesPerFrame = (int) (this.ring.maxBytesPerSlot() / InstancedEntityPipeline.ENTITY_INSTANCE_STRIDE);
        this.meshCache = geometryOwner == null ? new GpuModelPartMeshCache(ring) : geometryOwner.meshCache;
    }

    public void setRuntimeActive(boolean active) { runtimeActive = active; }
    public boolean isRuntimeActive() { return runtimeActive; }
    public void setGpuTimestampsEnabled(boolean enabled) { gpuTimestampsEnabled = enabled; }
    public long frameId() { return currentFrameId; }
    public GpuModelPartMeshCache meshCache() { return meshCache; }
    public FencedInstanceRing ring() { return ring; }
    public GpuTimestampProfiler gpuProfiler() { return gpuProfiler; }

    public Map<String,Object> baseInstanceHealth() {
        return baseTrial == null ? Map.of("requested", false) : baseTrial.health();
    }

    public void beginReload() {
        reloading = true;
        meshCache.invalidateGeneration(currentFrameId);
    }

    public void endReload() {
        reloading = false;
        meshCache.invalidateGeneration(currentFrameId);
    }

    public void invalidateWorldOrResources() {
        meshCache.invalidateGeneration(currentFrameId);
        if (cpuStaging.capacity() > 256 * 1024) {
            cpuStaging = ByteBuffer.allocateDirect(256 * 1024).order(ByteOrder.nativeOrder());
        }
        if (instancePool.size() > 8192) {
            instancePool.subList(8192, instancePool.size()).clear();
            instancePool.trimToSize();
        }
    }

    public void beginFrame() {
        // Close an interrupted draw with its original frame id before polling the ring.
        if (activeSlot != null) finishFrame();
        currentFrameId++;
        frameInstanceCount = 0;
        frameUploaded = false;
        frameDrewAny = false;
        framePreparedTypes.clear();
        ring.poll(currentFrameId);
        gpuProfiler.pollReady();
        var hw = dev.felle.optimizations.core.HardwareCapabilityProfile.current();
        boolean hwAllowed = hw == null || hw.decision("gpu_instancing").tier() != dev.felle.optimizations.core.HardwareCapabilityProfile.FeatureTier.UNSUPPORTED_FALLBACK;
        frameActive = runtimeActive && !disabledByError && !reloading && hwAllowed;
        baseGeneration = frameActive && baseTrial != null && baseTrial.ready(meshCache.generation())
                ? meshCache.generation() : 0L;
        usesBase = false;
        frameView = null;
        framesAttempted++;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    public GroupPlan prepareModelGroup(List<ModelFeatureRenderer.Submit<?>> submits,
                                       boolean isSolidPhase, boolean isTranslucentPhase, boolean strictlyOrdered) {
        if (!frameActive || submits == null || submits.isEmpty()) return null;
        boolean oitEnabled = Minecraft.getInstance().options.improvedTransparency().get();
        boolean translucentBinaryGroup = false;
        if (isSolidPhase) {
            if (strictlyOrdered) {
                return reject(Fallback.ORDERED_SOLID, submits.size());
            }
        } else if (isTranslucentPhase && !oitEnabled) {
            // For classic non-OIT translucentModels (e.g. player skins): require every submit in the group to have
            // opaque tint alpha (255) and a proven binary-alpha texture (alpha in {0, 255}), guaranteeing 100%
            // order-independent blending parity with depth testing. Any semi-transparent skin/entity keeps vanilla order.
            for (int i = 0; i < submits.size(); i++) {
                if (!isTranslucentBinaryEligible(submits.get(i))) {
                    return reject(Fallback.TRANSLUCENT_NOT_BINARY, submits.size());
                }
            }
            translucentBinaryGroup = true;
        } else {
            return reject(Fallback.OTHER_PHASE, submits.size());
        }
        if (IrisCompat.instancingBlocked(lane)) {
            return reject(Fallback.PASS_BLOCKED, submits.size());
        }
        int remainingBudget = maxInstancesPerFrame - frameInstanceCount;
        if (remainingBudget <= 0) {
            return reject(Fallback.CAPACITY, submits.size());
        }

        try {
            return collectGroup(submits, translucentBinaryGroup, oitEnabled, remainingBudget);
        } finally {
            // DrawSlice owns the staged range and mesh. No part or RenderType retained by scratch.
            releaseParts(0);
            submitScratch.clear();
            rtBuckets.clear();
            rtOrder.clear();
        }
    }

    private void releaseParts(int start) {
        while (poolCursor > start) {
            PartInstance part = instancePool.get(--poolCursor);
            part.next = null;
            part.mesh = null;
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private GroupPlan collectGroup(List<ModelFeatureRenderer.Submit<?>> submits, boolean translucentBinaryGroup,
                                   boolean oitEnabled, int remainingBudget) {

        List<ModelFeatureRenderer.Submit<?>> remainder = null;
        int admittedSubmits = 0;
        int groupParts = 0;
        long groupQuads = 0L;

        for (int i = 0; i < submits.size(); i++) {
            ModelFeatureRenderer.Submit<?> submit = submits.get(i);
            String unsupported = translucentBinaryGroup ? null : unsupportedKind(submit, oitEnabled);
            boolean layered = unsupported == null && layeredShield(submit);
            if (layered || unsupported != null) {
                if (!layered) unsupportedKinds.add(unsupported);
                if (admittedSubmits != 0) {
                    if (remainder == null) remainder = new ArrayList<>();
                    remainder.add(submit);
                }
                submitsFallback++;
                fallbackSubmitsByReason[(layered ? Fallback.LAYERED_SHIELD : Fallback.UNSUPPORTED_SUBMIT).ordinal()]++;
                continue;
            }
            RenderType rt = submit.renderType();
            RenderPipeline basePipeline = rt.pipeline();

            // Run setupAnim identically to vanilla ModelFeatureRenderer.prepareModel
            Model model = submit.model();
            model.setupAnim(submit.state());

            scratchPose.last().set(submit.pose());
            submitScratch.clear();
            int savedPoolCursor = poolCursor;
            int abgr = GpuInstancedItemRenderer.argbToAbgr(submit.tintedColor());
            int overlay = submit.overlayCoords();
            int light = submit.lightCoords();
            UvMapping uvMap = submit.uvMapping();
            float uOff = 0.0f, vOff = 0.0f, uScl = 1.0f, vScl = 1.0f;
            if (uvMap != null) {
                uOff = uvMap.getU(0.0f);
                vOff = uvMap.getV(0.0f);
                uScl = uvMap.getU(1.0f) - uOff;
                vScl = uvMap.getV(1.0f) - vOff;
            }
            boolean isOverlay = (basePipeline == RenderPipelines.ARMOR_DECAL_CUTOUT_NO_CULL || uvMap != null);

            boolean ok = collectParts(model.root(), scratchPose, abgr, overlay, light,
                uOff, vOff, uScl, vScl, remainingBudget - groupParts);
            if (!ok) {
                // Roll back any partial part records for this submit and route the whole submit to vanilla!
                releaseParts(savedPoolCursor);
                submitScratch.clear();
                if (admittedSubmits != 0) {
                    if (remainder == null) remainder = new ArrayList<>();
                    remainder.add(submit);
                }
                submitsFallback++;
                fallbackSubmitsByReason[Fallback.UNSUPPORTED_SUBMIT.ordinal()]++;
                continue;
            }

            if (!submitScratch.isEmpty()) {
                RenderTypeBucket rtBucket = rtBuckets.get(rt);
                if (rtBucket == null) {
                    rtBucket = new RenderTypeBucket(rt, basePipeline, isOverlay);
                    rtBuckets.put(rt, rtBucket);
                    rtOrder.add(rtBucket);
                } else if (isOverlay) {
                    rtBucket.overlayPass = true;
                }
                for (int p = 0; p < submitScratch.size(); p++) {
                    PartInstance inst = submitScratch.get(p);
                    PartBucket pb = rtBucket.parts.get(inst.mesh);
                    if (pb == null) {
                        pb = new PartBucket(inst.mesh);
                        rtBucket.parts.put(inst.mesh, pb);
                        rtBucket.partOrder.add(pb);
                    }
                    pb.append(inst);
                    groupQuads += inst.mesh.quadCount;
                }
                groupParts += submitScratch.size();
            }
            // Defer materializing a rejected prefix until the first admitted submit.
            // Fully rejected groups can use the original list, even for long glint runs.
            if (admittedSubmits == 0 && i != 0) {
                remainder = new ArrayList<>(i);
                for (int j = 0; j < i; j++) remainder.add(submits.get(j));
            }
            admittedSubmits++;
        }

        if (admittedSubmits == 0 || groupParts == 0) {
            // Note: if admittedSubmits > 0 but 0 visible parts (all parts invisible), we can still skip vanilla
            // cleanly when remainder == null; if 0 admittedSubmits, let vanilla run untouched.
            if (admittedSubmits == 0) {
                untouchedGroups++;
                groupsFallback++;
                return null; // each submit was already counted by reason above
            }
            return new GroupPlan(new PreparedBatch(currentFrameId, List.of(), 0), remainder);
        }

        // Preflight ring reservation BEFORE skipping vanilla buildGroup
        if (activeSlot == null) {
            activeSlot = ring.reserveFreeSlot(currentFrameId);
            if (activeSlot == null) {
                return reject(Fallback.RING_BUSY, admittedSubmits);
            }
        }

        int neededBytes = (frameInstanceCount + groupParts) * InstancedEntityPipeline.ENTITY_INSTANCE_STRIDE;
        ensureStagingCapacity(neededBytes);

        List<DrawSlice> slices = new ArrayList<>(rtOrder.size() * 4);
        int cursorBytes = frameInstanceCount * InstancedEntityPipeline.ENTITY_INSTANCE_STRIDE;
        long groupGeneration = baseGeneration;

        // Emit base buckets before decal/trim overlay buckets so all base armor writes depth before trims draw.
        for (int passPhase = 0; passPhase < 2; passPhase++) {
            boolean wantOverlay = (passPhase == 1);
            for (int r = 0; r < rtOrder.size(); r++) {
                RenderTypeBucket rtb = rtOrder.get(r);
                if (rtb.overlayPass != wantOverlay) continue;
                framePreparedTypes.computeIfAbsent(rtb.renderType, RenderType::prepare);
                for (int b = 0; b < rtb.partOrder.size(); b++) {
                    PartBucket pb = rtb.partOrder.get(b);
                    int count = pb.count;
                    linkedBuckets++;
                    if (count == 0) continue;
                    int sliceStart = cursorBytes;
                    if (BASE_INSTANCE && groupGeneration != 0L
                            && !baseTrial.admit(pb.mesh, sliceStart, count, neededBytes, meshCache.sharedQuadIbo()))
                        groupGeneration = 0L;
                    for (PartInstance inst = pb.first; inst != null; inst = inst.next) {
                        GpuInstancedItemRenderer.writeInstanceRecord(
                            cpuStaging, cursorBytes, inst.pose, inst.overlayCoords, inst.lightCoords, inst.abgrColor);
                        cpuStaging.putFloat(cursorBytes + 100, inst.uOffset);
                        cpuStaging.putFloat(cursorBytes + 104, inst.vOffset);
                        cpuStaging.putFloat(cursorBytes + 108, inst.uScale);
                        cpuStaging.putFloat(cursorBytes + 112, inst.vScale);
                        cursorBytes += InstancedEntityPipeline.ENTITY_INSTANCE_STRIDE;
                    }
                    slices.add(new DrawSlice(rtb.renderType, rtb.basePipeline, pb.mesh, sliceStart, count));
                }
            }
        }

        if (BASE_INSTANCE && baseTrial != null) {
            // Complete the proof before committing this group's plan. A rejected
            // batch keeps the original per-draw slices and zero firstInstance.
            if (groupGeneration != 0L && (cursorBytes != neededBytes
                    || groupGeneration != meshCache.generation() || slices.isEmpty())) groupGeneration = 0L;
            if (groupGeneration != 0L) usesBase = true;
            else baseTrial.rejected();
        }
        frameInstanceCount += groupParts;
        groupsAdmitted++;
        submitsAdmitted += admittedSubmits;
        partInstancesEmitted += groupParts;
        quadsEliminated += groupQuads;
        verticesEliminated += groupQuads * 4L;
        expandedBytesAvoided += groupQuads * 4L * 36L;

        return new GroupPlan(new PreparedBatch(currentFrameId, slices, groupParts, groupGeneration), remainder);
    }

    private GroupPlan reject(Fallback reason, int submits) {
        groupsFallback++;
        submitsFallback += submits;
        fallbackSubmitsByReason[reason.ordinal()] += submits;
        return null;
    }

    /** Submits left to the original path, by reason, since the last {@link #summaryAndReset}. */
    public String fallbackSummary() {
        StringBuilder sb = new StringBuilder();
        for (Fallback reason : Fallback.values()) {
            long count = fallbackSubmitsByReason[reason.ordinal()];
            if (count == 0) continue;
            sb.append(sb.isEmpty() ? "{" : ", ").append(reason).append('=').append(count);
        }
        if (sb.isEmpty()) return "none";
        return sb.append('}').append(" unsupported by kind=").append(unsupportedKinds.summary(8)).toString();
    }

    private static boolean isAffineUvMapping(UvMapping uvMapping) {
        if (uvMapping == null) return true;
        float u0 = uvMapping.getU(0.0f), u1 = uvMapping.getU(1.0f);
        float v0 = uvMapping.getV(0.0f), v1 = uvMapping.getV(1.0f);
        if (!Float.isFinite(u0) || !Float.isFinite(u1) || !Float.isFinite(v0) || !Float.isFinite(v1)) return false;
        float uMid = uvMapping.getU(0.5f), vMid = uvMapping.getV(0.5f);
        return Math.abs(uMid - (u0 + (u1 - u0) * 0.5f)) <= 1e-6f
            && Math.abs(vMid - (v0 + (v1 - v0) * 0.5f)) <= 1e-6f;
    }

    // A patterned shield uses a separate banner pass and depth-equal glint.
    // Mixing instanced depth with host-built overlay positions loses pixels.
    // Keep every layer on the host unless this is the known plain sprite.
    private static boolean layeredShield(ModelFeatureRenderer.Submit<?> submit) {
        if (submit == null || !(submit.model() instanceof ShieldModel)) return false;
        return !(submit.uvMapping() instanceof TextureAtlasSprite sprite)
            || sprite.getClass() != TextureAtlasSprite.class
            || !sprite.atlasLocation().equals(Sheets.SHIELD_BASE_NO_PATTERN.atlasLocation())
            || !sprite.contents().name().equals(Sheets.SHIELD_BASE_NO_PATTERN.texture());
    }

    /** Null when the submit can be instanced; otherwise what about it cannot be. */
    private String unsupportedKind(ModelFeatureRenderer.Submit<?> submit, boolean oitEnabled) {
        if (submit == null) return "empty";
        if (submit.sheetedDecalPose() != null) return "sheeted decal";
        if (!isAffineUvMapping(submit.uvMapping())) return "non-affine uv";
        RenderType rt = submit.renderType();
        if (rt == null) return "no render type";
        RenderPipeline base = rt.pipeline();
        if (base == RenderPipelines.ENTITY_TRANSLUCENT && oitEnabled) return "translucent with OIT";
        CompiledRenderPipeline compiled = InstancedEntityPipeline.compiledFor(base);
        if (compiled == null || compiled.isClosed()) return base.getLocation().getPath();
        return GpuInstancedItemRenderer.isFinitePose(submit.pose()) ? null : "non-finite pose";
    }

    private boolean isTranslucentBinaryEligible(ModelFeatureRenderer.Submit<?> submit) {
        if (submit == null || submit.sheetedDecalPose() != null || !isAffineUvMapping(submit.uvMapping())) return false;
        if ((submit.tintedColor() >>> 24) != 0xFF) return false;
        RenderType rt = submit.renderType();
        if (rt == null) return false;
        RenderPipeline base = rt.pipeline();
        if (base != RenderPipelines.ENTITY_TRANSLUCENT) return false;
        CompiledRenderPipeline compiled = InstancedEntityPipeline.compiledFor(base);
        if (compiled == null || compiled.isClosed()) return false;
        RenderTypeInfo info = RenderTypeInfo.of(rt);
        if (info.outline || info.texture == null || !info.alphaCutout) return false;
        if (!TextureOpacity.isBinaryAlpha(info.texture)) return false;
        return GpuInstancedItemRenderer.isFinitePose(submit.pose());
    }

    private boolean collectParts(ModelPart part, PoseStack poseStack, int abgr, int overlay, int light,
                                 float uOff, float vOff, float uScl, float vScl, int budgetLeft) {
        if (!part.visible) return true;
        ModelPartGpuAccessor acc = (ModelPartGpuAccessor) (Object) part;
        List<ModelPart.Cube> cubes = acc.fellesopt$cubes();
        Map<String, ModelPart> children = acc.fellesopt$children();
        if (cubes.isEmpty() && children.isEmpty()) return true;

        poseStack.pushPose();
        try {
            part.translateAndRotate(poseStack);
            if (!part.skipDraw && !cubes.isEmpty()) {
                if (submitScratch.size() >= budgetLeft) return false;
                PoseStack.Pose currentPose = poseStack.last();
                if (!GpuInstancedItemRenderer.isFinitePose(currentPose)) return false;
                GpuModelPartMeshCache.MeshEntry mesh = meshCache.getOrBuild(part, currentFrameId, lane == GpuLane.MAIN);
                if (mesh == null) return false;
                PartInstance inst = acquireInstance();
                inst.mesh = mesh;
                inst.pose.set(currentPose);
                inst.abgrColor = abgr;
                inst.overlayCoords = overlay;
                inst.lightCoords = light;
                inst.uOffset = uOff;
                inst.vOffset = vOff;
                inst.uScale = uScl;
                inst.vScale = vScl;
                submitScratch.add(inst);
            }
            if (!children.isEmpty()) {
                for (ModelPart child : children.values()) {
                    if (!collectParts(child, poseStack, abgr, overlay, light, uOff, vOff, uScl, vScl, budgetLeft)) {
                        return false;
                    }
                }
            }
            return true;
        } finally {
            poseStack.popPose();
        }
    }

    private PartInstance acquireInstance() {
        if (poolCursor < instancePool.size()) {
            return instancePool.get(poolCursor++);
        }
        PartInstance created = new PartInstance();
        instancePool.add(created);
        poolCursor++;
        return created;
    }

    public boolean uploadFrame() {
        if (frameUploaded) return activeSlot != null;
        if (frameInstanceCount <= 0 || activeSlot == null) return false;
        long bytes = (long) frameInstanceCount * InstancedEntityPipeline.ENTITY_INSTANCE_STRIDE;
        if (!ring.ensureSlotCapacity(activeSlot, bytes)) {
            ring.abandon(activeSlot);
            activeSlot = null;
            return false;
        }
        try {
            ring.upload(activeSlot, cpuStaging, bytes);
        } catch (RuntimeException | Error failure) {
            disabledByError = true;
            ring.abandon(activeSlot);
            activeSlot = null;
            throw failure;
        }
        if (BASE_INSTANCE && usesBase && activeSlot.inUse && activeSlot.inFlightFence == null
                && activeSlot.capacityBytes() >= bytes && !activeSlot.buffer().isClosed()
                && activeSlot.buffer().size() >= bytes) {
            frameView = activeSlot.buffer().slice(0L, bytes);
            baseTrial.frameView();
        }
        frameUploaded = true;
        instanceBytesUploaded += bytes;
        framesUsed++;
        return true;
    }

    public boolean executeBatch(PreparedBatch batch, OitStage oitStage, RenderPass pass) {
        if (batch == null || batch.slices.isEmpty() || oitStage != null) return false;
        boolean candidate = BASE_INSTANCE && baseTrial != null && batch.baseGeneration != 0L;
        if (candidate && (batch.attempted || !frameActive || disabledByError || reloading
                || batch.frameId != currentFrameId || !frameUploaded || activeSlot == null
                || !activeSlot.inUse || activeSlot.inFlightFence != null || activeSlot.buffer() == null
                || activeSlot.buffer().isClosed() || batch.baseGeneration != meshCache.generation()
                || !baseTrial.live(batch.baseGeneration))) {
            disabledByError = true;
            baseTrial.failed();
            throw new IllegalStateException("Prepared model experiment lost frame ownership or attempted replay");
        }
        if (batch.frameId != currentFrameId || batch.meshGeneration != meshCache.generation()
                || !frameUploaded || activeSlot == null || reloading) return false;
        GpuBuffer ibo = meshCache.sharedQuadIbo();
        if (candidate && (ibo == null || ibo.isClosed())) {
            disabledByError = true;
            baseTrial.failed();
            throw new IllegalStateException("Prepared model experiment lost its index buffer");
        }
        if (ibo == null) return false;

        boolean useBase = candidate && frameView != null
                && frameView.buffer() == activeSlot.buffer() && frameView.offset() == 0L
                && frameView.length() == (long)frameInstanceCount * InstancedEntityPipeline.ENTITY_INSTANCE_STRIDE
                && ModelBaseInstance.supports(pass)
                && !IrisCompat.instancingBlocked(lane);
        if (candidate && !useBase) baseTrial.rejected();
        boolean timed = gpuTimestampsEnabled && gpuProfiler.beginSpan(pass, currentFrameId);
        boolean pushed = false;
        try {
            pass.pushDebugGroup(() -> "FellesOpt GPU Instanced Models");
            pushed = true;
            RenderSystem.bindDefaultUniforms(pass);
            pass.setIndexBuffer(ibo, IndexType.SHORT);

            GpuBuffer instanceBuf = activeSlot.buffer();
            RenderType lastRt = null;
            CompiledRenderPipeline lastPipeline = null;

            for (int i = 0; i < batch.slices.size(); i++) {
                DrawSlice slice = batch.slices.get(i);
                CompiledRenderPipeline compiled = InstancedEntityPipeline.compiledFor(slice.basePipeline);
                if (compiled == null || compiled.isClosed()) {
                    throw new IllegalStateException("Prepared model pipeline became unavailable");
                }
                if (compiled != lastPipeline) {
                    pass.setPipeline(compiled);
                    lastPipeline = compiled;
                }
                if (slice.renderType != lastRt) {
                    PreparedRenderType prt = framePreparedTypes.get(slice.renderType);
                    if (prt == null) prt = slice.renderType.prepare();
                    ScissorState scissor = prt.scissorState();
                    if (scissor.enabled()) {
                        pass.enableScissor(scissor.x(), scissor.y(), scissor.width(), scissor.height());
                    }
                    pass.setUniform("DynamicTransforms", prt.dynamicTransforms());
                    for (PreparedRenderType.Texture tex : prt.textures()) {
                        pass.setUniform(tex.name(), tex.textureView(), tex.sampler());
                    }
                    lastRt = slice.renderType;
                }
                int firstInstance = 0;
                if (BASE_INSTANCE && useBase) {
                    pass.setVertexBuffer(0, slice.mesh.staticSlice);
                    if (i == 0) pass.setVertexBuffer(1, frameView);
                    firstInstance = slice.instanceOffsetBytes / InstancedEntityPipeline.ENTITY_INSTANCE_STRIDE;
                } else {
                    pass.setVertexBuffer(0, slice.mesh.vertexBuffer.slice());
                    long sliceLen = (long) slice.instanceCount * InstancedEntityPipeline.ENTITY_INSTANCE_STRIDE;
                    pass.setVertexBuffer(1, instanceBuf.slice(slice.instanceOffsetBytes, sliceLen));
                }
                // The driver can have consumed this slot even if the command throws.
                if (candidate && i == 0) batch.attempted = true;
                frameDrewAny = true;
                pass.drawIndexed(slice.mesh.indexCount, slice.instanceCount, 0, 0, firstInstance);
                drawCalls++;
            }
            pushed = false;
            pass.popDebugGroup();
            if (useBase) baseTrial.completed(batch.slices.size(), batch.slices.getFirst().instanceOffsetBytes == 0);
            return true;
        } catch (Throwable t) {
            disabledByError = true;
            if (candidate) {
                baseTrial.failed();
                if (pushed) {
                    try { pass.popDebugGroup(); }
                    catch (Throwable cleanup) { if (cleanup != t) t.addSuppressed(cleanup); }
                }
                // The group was already prepared. No second route is safe after an attempted draw.
                throw t;
            }
            LOG.error("FellesOptimizations GPU instanced models failed; disabling for this session", t);
            return false;
        } finally {
            if (timed) gpuProfiler.endSpan(pass);
        }
    }

    public void finishFrame() {
        frameView = null;
        usesBase = false;
        baseGeneration = 0L;
        if (activeSlot != null) {
            if (frameDrewAny) ring.commitAndFence(activeSlot, currentFrameId);
            else ring.abandon(activeSlot);
            activeSlot = null;
        }
        framePreparedTypes.clear();
        frameActive = false;
    }

    private void ensureStagingCapacity(int bytes) {
        if (cpuStaging.capacity() >= bytes) return;
        int next = Math.min((int) ring.maxBytesPerSlot(), Math.max(bytes, cpuStaging.capacity() * 2));
        ByteBuffer bigger = ByteBuffer.allocateDirect(next).order(ByteOrder.nativeOrder());
        if (frameInstanceCount > 0) {
            bigger.put(0, cpuStaging, 0, frameInstanceCount * InstancedEntityPipeline.ENTITY_INSTANCE_STRIDE);
        }
        cpuStaging = bigger;
    }

    public long submitsAdmitted() { return submitsAdmitted; }
    public long submitsFallback() { return submitsFallback; }
    public long partInstancesEmitted() { return partInstancesEmitted; }
    public long quadsEliminated() { return quadsEliminated; }
    public boolean disabledByError() { return disabledByError; }
    public long instanceBytesUploaded() { return instanceBytesUploaded; }
    public long drawCalls() { return drawCalls; }

    public String summaryAndReset() {
        StringBuilder sb = new StringBuilder();
        sb.append(String.format(Locale.ROOT,
            "GPU Instanced Models: frames=%d/%d groups_admitted=%d groups_fallback=%d submits_admitted=%d "
                + "submits_fallback=%d part_instances=%d quads_eliminated=%d vertices_eliminated=%d "
                + "expanded_bytes_avoided=%d instance_bytes_uploaded=%d draw_calls=%d%n",
            framesUsed, framesAttempted, groupsAdmitted, groupsFallback, submitsAdmitted, submitsFallback,
            partInstancesEmitted, quadsEliminated, verticesEliminated, expandedBytesAvoided,
            instanceBytesUploaded, drawCalls));
        sb.append(String.format(Locale.ROOT,
            "  Cache: entries=%d uploads=%d hits=%d misses=%d evictions=%d static_gpu_bytes=%d ring_active_bytes=%d "
                + "ring_retired_bytes=%d total_gpu_bytes=%d%n",
            meshCache.entries(), meshCache.uploads(), meshCache.hits(), meshCache.misses(), meshCache.evictions(),
            meshCache.staticGpuBytes(), ring.totalReservedBytes() - ring.retiredBytes(), ring.retiredBytes(),
            meshCache.staticGpuBytes() + ring.totalReservedBytes()));
        if (gpuProfiler.readySamples() > 0 || gpuProfiler.droppedSamples() > 0) {
            sb.append(String.format(Locale.ROOT,
                "  GPU timestamps: samples=%d dropped=%d mean_us=%.2f min_us=%.2f max_us=%.2f%n",
                gpuProfiler.readySamples(), gpuProfiler.droppedSamples(),
                gpuProfiler.meanMicros(), gpuProfiler.minMicros(), gpuProfiler.maxMicros()));
        }
        sb.append("  Fallback submits: ").append(fallbackSummary()).append('\n');
        Arrays.fill(fallbackSubmitsByReason, 0L);
        linkedBuckets = untouchedGroups = 0;
        unsupportedKinds.clear();
        framesAttempted = framesUsed = groupsAdmitted = groupsFallback = 0L;
        submitsAdmitted = submitsFallback = partInstancesEmitted = 0L;
        quadsEliminated = verticesEliminated = expandedBytesAvoided = instanceBytesUploaded = drawCalls = 0L;
        gpuProfiler.resetCounters();
        return sb.toString();
    }

    @Override
    public void close() {
        finishFrame();
        if (baseTrial != null) baseTrial.invalidate("renderer closed");
        if (lane == GpuLane.MAIN) meshCache.close();
        ring.close();
        gpuProfiler.close();
    }

    public static void shutdown() {
        SUN_SHADOW.close();
        REFLECTION.close();
        INSTANCE.close();
    }
}
