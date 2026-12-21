package dev.felle.optimizations.render.gpu;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import dev.felle.optimizations.compat.IrisCompat;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.renderer.feature.ItemFeatureRenderer;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.oit.OitStage;
import net.minecraft.client.renderer.rendertype.PreparedRenderType;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.world.item.ItemDisplayContext;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Persistent GPU-resident instanced item renderer.
 *
 * <p>Owns the bounded {@link GpuItemMeshCache}, 3-slot {@link FencedInstanceRing} (3 Ãƒâ€” 1 MiB dynamic instance slots,
 * 3 MiB static mesh cap, 8 MiB combined ceiling), per-frame CPU staging buffer and optional GPU timestamp queries.
 * Render-thread only. Fails closed to vanilla on any unsupported pass, shader pack, OIT stage, budget pressure or
 * runtime error.
 */
public final class GpuInstancedItemRenderer implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger("FellesOptimizationsGpuItems");

    public static final int RING_SLOTS = 16;
    public static final long MAX_BYTES_PER_SLOT = 1024L * 1024L; // 1 MiB -> up to 10,485 instances/frame
    public static final int MAX_INSTANCES_PER_FRAME = (int) (MAX_BYTES_PER_SLOT / InstancedItemPipeline.INSTANCE_STRIDE);

    public enum FallbackReason {
        DISABLED,
        PIPELINE_UNAVAILABLE,
        IRIS_OR_ALTERNATE_PASS,
        RELOADING,
        NOT_SOLID_PHASE,
        STRICTLY_ORDERED,
        RING_BUSY,
        INSTANCE_CAPACITY,
        OIT_STAGE_AT_EXECUTE,
        STALE_GENERATION,
        EXECUTION_ERROR
    }

    public static final class DrawChunk {
        final GpuItemMeshCache.MeshEntry mesh;
        final PreparedRenderType preparedRenderType;
        final boolean glint;
        final int instanceOffsetBytes;
        final int instanceCount;

        DrawChunk(GpuItemMeshCache.MeshEntry mesh, PreparedRenderType preparedRenderType,
                  boolean glint, int instanceOffsetBytes, int instanceCount) {
            this.mesh = mesh;
            this.preparedRenderType = preparedRenderType;
            this.glint = glint;
            this.instanceOffsetBytes = instanceOffsetBytes;
            this.instanceCount = instanceCount;
        }
    }

    public static final class PreparedBatch {
        final long frameId;
        final long generation;
        final List<DrawChunk> draws;
        final int totalInstances;
        final int totalQuads;
        boolean executed;

        PreparedBatch(long frameId, long generation, List<DrawChunk> draws, int totalInstances, int totalQuads) {
            this.frameId = frameId;
            this.generation = generation;
            this.draws = draws;
            this.totalInstances = totalInstances;
            this.totalQuads = totalQuads;
        }

        public int totalInstances() { return totalInstances; }
        public int totalQuads() { return totalQuads; }
        public int drawCallCount() { return draws.size(); }
    }

    public record OwnedInstance(
        List<BakedQuad> quads,
        PoseStack.Pose pose,
        int lightCoords,
        int overlayCoords,
        int argbColor
    ) {}

    public record GroupPlan(PreparedBatch gpuBatch, List<ItemFeatureRenderer.Submit> vanillaRemainder) {}

    // Switches that apply to every lane. Declared before the instances so their initializers have run.
    private static boolean reloading;
    private static boolean runtimeActive = true;
    private static boolean gpuTimestampsEnabled = Boolean.getBoolean("fellesopt.gpuTimestamps");
    private static boolean allowGroundItems = !Boolean.getBoolean("fellesopt.gpuItemsNoGround");
    private static boolean allowFirstPerson = !Boolean.getBoolean("fellesopt.gpuItemsNoFirstPerson");
    private static boolean allowExtendedContexts = !Boolean.getBoolean("fellesopt.gpuItemsNoExtendedContexts");
    private static boolean wholeGroupOnly = Boolean.getBoolean("fellesopt.gpuItemsWholeGroupOnly");

    private static final GpuInstancedItemRenderer INSTANCE = new GpuInstancedItemRenderer(GpuLane.MAIN, null);
    private static final GpuInstancedItemRenderer SUN_SHADOW = new GpuInstancedItemRenderer(GpuLane.SUN_SHADOW, INSTANCE);
    private static final GpuInstancedItemRenderer REFLECTION = new GpuInstancedItemRenderer(GpuLane.REFLECTION, INSTANCE);

    /** The main lane; it also owns the shared mesh cache. */
    public static GpuInstancedItemRenderer instance() {
        return INSTANCE;
    }

    public static GpuInstancedItemRenderer forLane(GpuLane lane) {
        return switch (lane) {
            case MAIN -> INSTANCE;
            case SUN_SHADOW -> SUN_SHADOW;
            case REFLECTION -> REFLECTION;
        };
    }

    private final GpuLane lane;
    private final FencedInstanceRing ring;
    private final int maxInstancesPerFrame;
    private final GpuItemMeshCache meshCache;
    private final GpuTimestampProfiler gpuProfiler = new GpuTimestampProfiler();

    private ByteBuffer cpuStaging = ByteBuffer.allocateDirect(64 * 1024).order(ByteOrder.nativeOrder());
    private int frameInstanceCount;
    private long currentFrameId;
    private FencedInstanceRing.Slot activeSlot;
    private boolean frameActive;
    private boolean frameUploaded;
    private boolean frameDrewAny;
    private boolean disabledByError;

    // Per-group scratch bucket map (reused across groups to avoid allocation)
    private final IdentityHashMap<GpuItemMeshCache.MeshEntry, List<Object>> bucketScratch = new IdentityHashMap<>();
    private final List<GpuItemMeshCache.MeshEntry> bucketOrder = new ArrayList<>();
    private final IdentityHashMap<GpuItemMeshCache.MeshEntry, List<Object>> glintBucketScratch = new IdentityHashMap<>();
    private final List<GpuItemMeshCache.MeshEntry> glintBucketOrder = new ArrayList<>();
    private final List<List<Object>> listPool = new ArrayList<>();
    private final IdentityHashMap<RenderType, PreparedRenderType> framePreparedTypes = new IdentityHashMap<>();

    // Counters
    private long framesAttempted;
    private long framesUsed;
    private long groupsAdmitted;
    private long groupsFallback;
    private long submitsAdmitted;
    private long submitsFallback;
    private long quadsEliminated;
    private long verticesEliminated;
    private long expandedBytesAvoided;
    private long instanceBytesUploaded;
    private long instancedDrawCalls;
    private final EnumMap<FallbackReason, Long> fallbacks = new EnumMap<>(FallbackReason.class);
    private final EnumMap<GpuItemMeshCache.RejectReason, Long> meshRejects = new EnumMap<>(GpuItemMeshCache.RejectReason.class);

    private GpuInstancedItemRenderer(GpuLane lane, GpuInstancedItemRenderer geometryOwner) {
        this.lane = lane;
        int slots = dev.felle.optimizations.core.HardwareCapabilityProfile.recommendedRingSlotsForSystem(6);
        long maxSlotBytes = dev.felle.optimizations.core.HardwareCapabilityProfile.recommendedMaxSlotBytesForSystem(MAX_BYTES_PER_SLOT);
        this.ring = new FencedInstanceRing(lane == GpuLane.MAIN ? "fellesopt-item-inst" : "fellesopt-item-inst-" + lane.name().toLowerCase(Locale.ROOT),
            slots, maxSlotBytes);
        this.maxInstancesPerFrame = (int) (this.ring.maxBytesPerSlot() / InstancedItemPipeline.INSTANCE_STRIDE);
        this.meshCache = geometryOwner == null ? new GpuItemMeshCache(ring) : geometryOwner.meshCache;
    }

    public long frameId() { return currentFrameId; }

    public GpuItemMeshCache meshCache() { return meshCache; }
    public FencedInstanceRing ring() { return ring; }
    public GpuTimestampProfiler gpuProfiler() { return gpuProfiler; }

    public void setGpuTimestampsEnabled(boolean enabled) {
        gpuTimestampsEnabled = enabled;
    }

    public void setAllowGroundItems(boolean allow) {
        allowGroundItems = allow;
    }

    public void setWholeGroupOnly(boolean wholeOnly) {
        wholeGroupOnly = wholeOnly;
    }

    public void setRuntimeActive(boolean active) {
        runtimeActive = active;
    }

    public boolean isRuntimeActive() {
        return runtimeActive;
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
        if (cpuStaging.capacity() > 64 * 1024) {
            cpuStaging = ByteBuffer.allocateDirect(64 * 1024).order(ByteOrder.nativeOrder());
        }
    }

    /** Called at the start of {@code FeatureRenderDispatcher} frame preparation (render thread). */
    public void beginFrame() {
        // Close an interrupted draw with its original frame id before polling the ring.
        if (activeSlot != null) finishFrame();
        currentFrameId++;
        frameInstanceCount = 0;
        frameUploaded = false;
        frameDrewAny = false;
        if (!FencedInstanceRing.IDLE_POLL || !framePreparedTypes.isEmpty()) framePreparedTypes.clear();
        ring.poll(currentFrameId);
        gpuProfiler.pollReady();
        var hw = dev.felle.optimizations.core.HardwareCapabilityProfile.current();
        boolean hwAllowed = hw == null || hw.decision("gpu_instancing").tier() != dev.felle.optimizations.core.HardwareCapabilityProfile.FeatureTier.UNSUPPORTED_FALLBACK;
        frameActive = runtimeActive && !disabledByError && !reloading && hwAllowed;
        framesAttempted++;
    }

    /**
     * Classifies and prepares a built-in {@link ItemFeatureRenderer} group at its exact original slot.
     *
     * <p>Returns {@code null} if nothing in the group is admitted (caller runs vanilla untouched). Otherwise returns a
     * {@link GroupPlan} containing the GPU batch and any ineligible submits that still run through vanilla.
     */
    public GroupPlan prepareItemGroup(List<ItemFeatureRenderer.Submit> submits, boolean isSolidPhase, boolean strictlyOrdered) {
        if (!frameActive || submits == null || submits.isEmpty()) {
            if (disabledByError) recordFallback(FallbackReason.DISABLED);
            else if (reloading) recordFallback(FallbackReason.RELOADING);
            return rejectGroup(submits);
        }
        if (!isSolidPhase) {
            recordFallback(FallbackReason.NOT_SOLID_PHASE);
            return rejectGroup(submits);
        }
        if (strictlyOrdered) {
            recordFallback(FallbackReason.STRICTLY_ORDERED);
            return rejectGroup(submits);
        }
        if (IrisCompat.instancingBlocked(lane)) {
            recordFallback(FallbackReason.IRIS_OR_ALTERNATE_PASS);
            return rejectGroup(submits);
        }
        CompiledRenderPipeline cutout = InstancedItemPipeline.compiledOrNull();
        if (cutout == null || cutout.isClosed()) {
            recordFallback(FallbackReason.PIPELINE_UNAVAILABLE);
            return rejectGroup(submits);
        }

        int remainingBudget = maxInstancesPerFrame - frameInstanceCount;
        if (remainingBudget <= 0) {
            recordFallback(FallbackReason.INSTANCE_CAPACITY);
            return rejectGroup(submits);
        }

        clearBuckets();
        List<ItemFeatureRenderer.Submit> remainder = null;
        int admittedCount = 0;
        int admittedQuads = 0;
        GpuItemMeshCache.RejectReason[] rejectOut = new GpuItemMeshCache.RejectReason[1];

        for (int i = 0; i < submits.size(); i++) {
            ItemFeatureRenderer.Submit submit = submits.get(i);
            GpuItemMeshCache.MeshEntry mesh = classifyBuiltInSubmit(submit, rejectOut);
            if (mesh == null || admittedCount >= remainingBudget) {
                if (admittedCount >= remainingBudget && mesh != null) {
                    recordFallback(FallbackReason.INSTANCE_CAPACITY);
                } else if (rejectOut[0] != null && rejectOut[0] != GpuItemMeshCache.RejectReason.NONE) {
                    recordMeshReject(rejectOut[0]);
                }
                if (wholeGroupOnly) {
                    clearBuckets();
                    groupsFallback++;
                    submitsFallback += submits.size();
                    return null;
                }
                if (remainder == null) remainder = new ArrayList<>();
                remainder.add(submit);
                submitsFallback++;
                continue;
            }
            if (submit.foilType() == ItemStackRenderState.FoilType.STANDARD) {
                addToGlintBucket(mesh, submit);
            } else {
                addToBucket(mesh, submit);
            }
            admittedCount++;
            admittedQuads += mesh.quadCount;
        }

        if (admittedCount == 0) {
            clearBuckets();
            groupsFallback++;
            return null;
        }

        // Preflight: reserve the ring slot BEFORE committing so upload cannot fail after skipping vanilla.
        if (activeSlot == null) {
            activeSlot = ring.reserveFreeSlot(currentFrameId);
            if (activeSlot == null) {
                clearBuckets();
                recordFallback(FallbackReason.RING_BUSY);
                groupsFallback++;
                submitsFallback += admittedCount;
                return null;
            }
        }

        // Pack all bucketed instances contiguously per mesh so each mesh executes in a single instanced draw call.
        int startBytes = frameInstanceCount * InstancedItemPipeline.INSTANCE_STRIDE;
        int neededBytes = (frameInstanceCount + admittedCount) * InstancedItemPipeline.INSTANCE_STRIDE;
        ensureStagingCapacity(neededBytes);

        List<DrawChunk> chunks = new ArrayList<>(bucketOrder.size() + glintBucketOrder.size());
        int cursorBytes = startBytes;
        for (int b = 0; b < bucketOrder.size(); b++) {
            GpuItemMeshCache.MeshEntry mesh = bucketOrder.get(b);
            List<Object> list = bucketScratch.get(mesh);
            int count = list.size();
            PreparedRenderType prt = framePreparedTypes.computeIfAbsent(mesh.materialRenderType, RenderType::prepare);
            int chunkOffset = cursorBytes;
            for (int k = 0; k < count; k++) {
                ItemFeatureRenderer.Submit s = (ItemFeatureRenderer.Submit) list.get(k);
                int abgr = argbToAbgr(resolveUniformArgb(s.quads(), s.tintLayers()));
                writeInstanceRecord(cpuStaging, cursorBytes, s.pose(), s.overlayCoords(), s.lightCoords(), abgr);
                cursorBytes += InstancedItemPipeline.INSTANCE_STRIDE;
            }
            // Preserve Sodium's animated/active sprite tracking for accepted sprites.
            for (TextureAtlasSprite sprite : mesh.uniqueSprites) {
                SodiumGpuCompat.markSpriteActive(sprite);
            }
            chunks.add(new DrawChunk(mesh, prt, false, chunkOffset, count));
        }
        for (int b = 0; b < glintBucketOrder.size(); b++) {
            GpuItemMeshCache.MeshEntry mesh = glintBucketOrder.get(b);
            List<Object> list = glintBucketScratch.get(mesh);
            int count = list.size();
            PreparedRenderType prt = framePreparedTypes.computeIfAbsent(mesh.glintRenderType, RenderType::prepare);
            int chunkOffset = cursorBytes;
            for (int k = 0; k < count; k++) {
                ItemFeatureRenderer.Submit s = (ItemFeatureRenderer.Submit) list.get(k);
                int abgr = argbToAbgr(resolveUniformArgb(s.quads(), s.tintLayers()));
                writeInstanceRecord(cpuStaging, cursorBytes, s.pose(), s.overlayCoords(), s.lightCoords(), abgr);
                cursorBytes += InstancedItemPipeline.INSTANCE_STRIDE;
            }
            for (TextureAtlasSprite sprite : mesh.uniqueSprites) {
                SodiumGpuCompat.markSpriteActive(sprite);
            }
            chunks.add(new DrawChunk(mesh, prt, true, chunkOffset, count));
        }
        clearBuckets();

        frameInstanceCount += admittedCount;
        groupsAdmitted++;
        submitsAdmitted += admittedCount;
        quadsEliminated += admittedQuads;
        verticesEliminated += (long) admittedQuads * 4L;
        expandedBytesAvoided += (long) admittedQuads * 144L;

        PreparedBatch batch = new PreparedBatch(currentFrameId, meshCache.generation(), chunks, admittedCount, admittedQuads);
        return new GroupPlan(batch, remainder);
    }

    /**
     * Prepares a batch of fixture-owned instances (used by XG-2 verification without modifying built-in renderers).
     */
    public PreparedBatch prepareOwnedBatch(List<OwnedInstance> instances) {
        if (!frameActive || instances == null || instances.isEmpty()) return null;
        CompiledRenderPipeline cutout = InstancedItemPipeline.compiledOrNull();
        if (cutout == null || cutout.isClosed()) {
            recordFallback(FallbackReason.PIPELINE_UNAVAILABLE);
            return null;
        }
        if (frameInstanceCount + instances.size() > MAX_INSTANCES_PER_FRAME) {
            recordFallback(FallbackReason.INSTANCE_CAPACITY);
            return null;
        }
        clearBuckets();
        GpuItemMeshCache.RejectReason[] rejectOut = new GpuItemMeshCache.RejectReason[1];
        int admitted = 0;
        int quads = 0;
        for (int i = 0; i < instances.size(); i++) {
            OwnedInstance inst = instances.get(i);
            if (!isFinitePose(inst.pose())) continue;
            GpuItemMeshCache.MeshEntry mesh = meshCache.getOrBuild(inst.quads(), false, currentFrameId,
                lane == GpuLane.MAIN, rejectOut);
            if (mesh == null) {
                if (rejectOut[0] != null) recordMeshReject(rejectOut[0]);
                continue;
            }
            addToBucket(mesh, inst);
            admitted++;
            quads += mesh.quadCount;
        }
        if (admitted == 0) {
            clearBuckets();
            return null;
        }
        if (activeSlot == null) {
            activeSlot = ring.reserveFreeSlot(currentFrameId);
            if (activeSlot == null) {
                clearBuckets();
                recordFallback(FallbackReason.RING_BUSY);
                return null;
            }
        }
        int startBytes = frameInstanceCount * InstancedItemPipeline.INSTANCE_STRIDE;
        ensureStagingCapacity((frameInstanceCount + admitted) * InstancedItemPipeline.INSTANCE_STRIDE);
        List<DrawChunk> chunks = new ArrayList<>(bucketOrder.size());
        int cursorBytes = startBytes;
        for (int b = 0; b < bucketOrder.size(); b++) {
            GpuItemMeshCache.MeshEntry mesh = bucketOrder.get(b);
            List<Object> list = bucketScratch.get(mesh);
            int count = list.size();
            PreparedRenderType prt = framePreparedTypes.computeIfAbsent(mesh.materialRenderType, RenderType::prepare);
            int chunkOffset = cursorBytes;
            for (int k = 0; k < count; k++) {
                OwnedInstance inst = (OwnedInstance) list.get(k);
                writeInstanceRecord(cpuStaging, cursorBytes, inst.pose(), inst.overlayCoords(), inst.lightCoords(),
                    argbToAbgr(inst.argbColor()));
                cursorBytes += InstancedItemPipeline.INSTANCE_STRIDE;
            }
            chunks.add(new DrawChunk(mesh, prt, false, chunkOffset, count));
        }
        clearBuckets();
        frameInstanceCount += admitted;
        return new PreparedBatch(currentFrameId, meshCache.generation(), chunks, admitted, quads);
    }

    /** Uploads all staged instances for this frame in one contiguous write (called in {@code finishPrepare}, outside RenderPass). */
    public boolean uploadFrame() {
        if (frameUploaded) return activeSlot != null;
        if (frameInstanceCount <= 0 || activeSlot == null) return false;
        long bytes = (long) frameInstanceCount * InstancedItemPipeline.INSTANCE_STRIDE;
        if (!ring.ensureSlotCapacity(activeSlot, bytes)) {
            ring.abandon(activeSlot);
            activeSlot = null;
            recordFallback(FallbackReason.INSTANCE_CAPACITY);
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
        frameUploaded = true;
        instanceBytesUploaded += bytes;
        framesUsed++;
        return true;
    }

    /** Executes one prepared GPU instanced batch inside the active {@link RenderPass} at its exact group slot. */
    public boolean executeBatch(PreparedBatch batch, OitStage oitStage, RenderPass pass) {
        if (batch == null || batch.draws.isEmpty()) return false;
        if (oitStage != null) {
            recordFallback(FallbackReason.OIT_STAGE_AT_EXECUTE);
            return false;
        }
        if (batch.frameId != currentFrameId || batch.generation != meshCache.generation()) {
            recordFallback(FallbackReason.STALE_GENERATION);
            return false;
        }
        if (!frameUploaded) {
            // Owned fixture path where finishPrepare may not have triggered upload yet
            return false;
        }
        if (activeSlot == null) return false;
        CompiledRenderPipeline compiledCutout = InstancedItemPipeline.compiledOrNull();
        CompiledRenderPipeline compiledGlint = InstancedItemPipeline.compiledGlintOrNull();
        // Glint draws are appended after all plain draws. Check both before issuing any command.
        if (compiledCutout == null || compiledCutout.isClosed()
                || (batch.draws.getLast().glint && (compiledGlint == null || compiledGlint.isClosed()))) {
            disabledByError = true;
            recordFallback(FallbackReason.PIPELINE_UNAVAILABLE);
            return false;
        }
        GpuBuffer indexBuffer = meshCache.sharedIndexBuffer();
        if (indexBuffer == null) return false;

        boolean timed = gpuTimestampsEnabled && gpuProfiler.beginSpan(pass, currentFrameId);
        try {
            pass.pushDebugGroup(() -> "FellesOpt GPU Instanced Items");
            GpuBuffer instanceBuffer = activeSlot.buffer();
            CompiledRenderPipeline activePipeline = null;
            PreparedRenderType lastPrt = null;
            for (int i = 0; i < batch.draws.size(); i++) {
                DrawChunk chunk = batch.draws.get(i);
                if (chunk.mesh.retired) continue;
                CompiledRenderPipeline needed = chunk.glint ? compiledGlint : compiledCutout;
                if (needed != activePipeline) {
                    pass.setPipeline(needed);
                    RenderSystem.bindDefaultUniforms(pass);
                    pass.setIndexBuffer(indexBuffer, meshCache.sharedIndexType());
                    activePipeline = needed;
                    lastPrt = null;
                }
                PreparedRenderType prt = chunk.preparedRenderType;
                if (prt != lastPrt) {
                    if (prt.scissorState().enabled()) {
                        pass.enableScissor(prt.scissorState().x(), prt.scissorState().y(),
                            prt.scissorState().width(), prt.scissorState().height());
                    }
                    pass.setUniform("DynamicTransforms", prt.dynamicTransforms());
                    for (PreparedRenderType.Texture tex : prt.textures()) {
                        pass.setUniform(tex.name(), tex.textureView(), tex.sampler());
                    }
                    lastPrt = prt;
                }
                long instanceSliceLen = (long) chunk.instanceCount * InstancedItemPipeline.INSTANCE_STRIDE;
                pass.setVertexBuffer(0, chunk.mesh.vertexBuffer.slice());
                pass.setVertexBuffer(1, instanceBuffer.slice(chunk.instanceOffsetBytes, instanceSliceLen));
                // The driver can have consumed this slot even if the command throws.
                frameDrewAny = true;
                pass.drawIndexed(chunk.mesh.indexCount, chunk.instanceCount, 0, 0, 0);
                instancedDrawCalls++;
            }
            pass.popDebugGroup();
            batch.executed = true;
            return true;
        } catch (Throwable t) {
            disabledByError = true;
            recordFallback(FallbackReason.EXECUTION_ERROR);
            LOG.error("FellesOptimizations GPU instanced item execution failed; disabling for this session", t);
            return false;
        } finally {
            if (timed) gpuProfiler.endSpan(pass);
        }
    }

    /** Ends the frame outside the RenderPass, fencing the ring slot if any GPU draws were submitted. */
    public void finishFrame() {
        if (activeSlot != null) {
            if (frameDrewAny) {
                ring.commitAndFence(activeSlot, currentFrameId);
            } else {
                ring.abandon(activeSlot);
            }
            activeSlot = null;
        }
        if (!FencedInstanceRing.IDLE_POLL || !framePreparedTypes.isEmpty()) framePreparedTypes.clear();
        frameActive = false;
    }

    private GpuItemMeshCache.MeshEntry classifyBuiltInSubmit(ItemFeatureRenderer.Submit submit,
                                                             GpuItemMeshCache.RejectReason[] rejectOut) {
        rejectOut[0] = GpuItemMeshCache.RejectReason.NONE;
        if (submit.outlineColor() != 0) return null;
        ItemStackRenderState.FoilType foil = submit.foilType();
        boolean isGlint;
        if (foil == ItemStackRenderState.FoilType.NONE) {
            isGlint = false;
        } else if (foil == ItemStackRenderState.FoilType.STANDARD) {
            CompiledRenderPipeline glint = InstancedItemPipeline.compiledGlintOrNull();
            if (glint == null || glint.isClosed()) return null;
            isGlint = true;
        } else {
            return null;
        }
        ItemDisplayContext ctx = submit.displayContext();
        boolean eligibleContext = ctx == ItemDisplayContext.THIRD_PERSON_LEFT_HAND
            || ctx == ItemDisplayContext.THIRD_PERSON_RIGHT_HAND
            || (allowGroundItems && ctx == ItemDisplayContext.GROUND)
            || (allowFirstPerson && (ctx == ItemDisplayContext.FIRST_PERSON_LEFT_HAND
                || ctx == ItemDisplayContext.FIRST_PERSON_RIGHT_HAND))
            || (allowExtendedContexts && (ctx == ItemDisplayContext.FIXED || ctx == ItemDisplayContext.HEAD));
        if (!eligibleContext) return null;
        if (!isFinitePose(submit.pose())) return null;
        if (!hasUniformTint(submit.quads(), submit.tintLayers())) {
            return null;
        }
        GpuItemMeshCache.MeshEntry mesh = meshCache.getOrBuild(submit.quads(), true, currentFrameId,
            lane == GpuLane.MAIN, rejectOut);
        if (mesh == null) return null;
        if (isGlint && mesh.glintRenderType == null) return null;
        return mesh;
    }

    public static boolean hasUniformTint(List<BakedQuad> quads, int[] tints) {
        if (tints == null || tints.length == 0 || quads.isEmpty()) return true;
        int first = resolveQuadArgb(quads.get(0).materialInfo(), tints);
        for (int i = 1; i < quads.size(); i++) {
            if (resolveQuadArgb(quads.get(i).materialInfo(), tints) != first) {
                return false;
            }
        }
        return true;
    }

    public static int resolveUniformArgb(List<BakedQuad> quads, int[] tints) {
        if (tints == null || tints.length == 0 || quads.isEmpty()) return -1;
        return resolveQuadArgb(quads.get(0).materialInfo(), tints);
    }

    private static int resolveQuadArgb(BakedQuad.MaterialInfo info, int[] tints) {
        if (!info.isTinted()) return -1;
        int idx = info.tintIndex();
        return idx >= 0 && idx < tints.length ? tints[idx] : -1;
    }

    public static boolean isFinitePose(PoseStack.Pose pose) {
        if (pose == null) return false;
        Matrix4f m = pose.pose();
        Matrix3f n = pose.normal();
        return Float.isFinite(m.m00()) && Float.isFinite(m.m10()) && Float.isFinite(m.m20()) && Float.isFinite(m.m30())
            && Float.isFinite(m.m01()) && Float.isFinite(m.m11()) && Float.isFinite(m.m21()) && Float.isFinite(m.m31())
            && Float.isFinite(m.m02()) && Float.isFinite(m.m12()) && Float.isFinite(m.m22()) && Float.isFinite(m.m32())
            && Float.isFinite(n.m00()) && Float.isFinite(n.m10()) && Float.isFinite(n.m20())
            && Float.isFinite(n.m01()) && Float.isFinite(n.m11()) && Float.isFinite(n.m21())
            && Float.isFinite(n.m02()) && Float.isFinite(n.m12()) && Float.isFinite(n.m22());
    }

    public static void writeInstanceRecord(ByteBuffer buf, int offset, PoseStack.Pose pose,
                                           int overlayCoords, int lightCoords, int abgrColor) {
        Matrix4f m = pose.pose();
        Matrix3f n = pose.normal();
        buf.putFloat(offset, m.m00());
        buf.putFloat(offset + 4, m.m10());
        buf.putFloat(offset + 8, m.m20());
        buf.putFloat(offset + 12, m.m30());

        buf.putFloat(offset + 16, m.m01());
        buf.putFloat(offset + 20, m.m11());
        buf.putFloat(offset + 24, m.m21());
        buf.putFloat(offset + 28, m.m31());

        buf.putFloat(offset + 32, m.m02());
        buf.putFloat(offset + 36, m.m12());
        buf.putFloat(offset + 40, m.m22());
        buf.putFloat(offset + 44, m.m32());

        buf.putFloat(offset + 48, n.m00());
        buf.putFloat(offset + 52, n.m10());
        buf.putFloat(offset + 56, n.m20());
        buf.putFloat(offset + 60, 0.0f);

        buf.putFloat(offset + 64, n.m01());
        buf.putFloat(offset + 68, n.m11());
        buf.putFloat(offset + 72, n.m21());

        buf.putFloat(offset + 76, n.m02());
        buf.putFloat(offset + 80, n.m12());
        buf.putFloat(offset + 84, n.m22());

        buf.putInt(offset + 88, abgrColor);
        buf.putInt(offset + 92, overlayCoords);
        buf.putInt(offset + 96, lightCoords);
    }

    public static int argbToAbgr(int argb) {
        return (argb & 0xFF00FF00) | ((argb & 0x00FF0000) >>> 16) | ((argb & 0x000000FF) << 16);
    }

    private void ensureStagingCapacity(int bytes) {
        if (cpuStaging.capacity() >= bytes) return;
        int next = Math.min((int) ring.maxBytesPerSlot(), Math.max(bytes, cpuStaging.capacity() * 2));
        ByteBuffer bigger = ByteBuffer.allocateDirect(next).order(ByteOrder.nativeOrder());
        if (frameInstanceCount > 0) {
            int used = frameInstanceCount * InstancedItemPipeline.INSTANCE_STRIDE;
            bigger.put(0, cpuStaging, 0, used);
        }
        cpuStaging = bigger;
    }

    private void addToBucket(GpuItemMeshCache.MeshEntry mesh, Object item) {
        List<Object> list = bucketScratch.get(mesh);
        if (list == null) {
            list = listPool.isEmpty() ? new ArrayList<>(16) : listPool.remove(listPool.size() - 1);
            bucketScratch.put(mesh, list);
            bucketOrder.add(mesh);
        }
        list.add(item);
    }

    private void addToGlintBucket(GpuItemMeshCache.MeshEntry mesh, Object item) {
        List<Object> list = glintBucketScratch.get(mesh);
        if (list == null) {
            list = listPool.isEmpty() ? new ArrayList<>(16) : listPool.remove(listPool.size() - 1);
            glintBucketScratch.put(mesh, list);
            glintBucketOrder.add(mesh);
        }
        list.add(item);
    }

    private void clearBuckets() {
        for (int i = 0; i < bucketOrder.size(); i++) {
            List<Object> list = bucketScratch.get(bucketOrder.get(i));
            if (list != null) {
                list.clear();
                if (listPool.size() < 64) listPool.add(list);
            }
        }
        bucketScratch.clear();
        bucketOrder.clear();
        for (int i = 0; i < glintBucketOrder.size(); i++) {
            List<Object> list = glintBucketScratch.get(glintBucketOrder.get(i));
            if (list != null) {
                list.clear();
                if (listPool.size() < 64) listPool.add(list);
            }
        }
        glintBucketScratch.clear();
        glintBucketOrder.clear();
    }

    private GroupPlan rejectGroup(List<ItemFeatureRenderer.Submit> submits) {
        if (submits != null && !submits.isEmpty()) {
            groupsFallback++;
            submitsFallback += submits.size();
        }
        return null;
    }

    private void recordFallback(FallbackReason reason) {
        fallbacks.merge(reason, 1L, Long::sum);
    }

    private void recordMeshReject(GpuItemMeshCache.RejectReason reason) {
        meshRejects.merge(reason, 1L, Long::sum);
    }

    public String summaryAndReset() {
        long totalGpuBytes = meshCache.staticGpuBytes() + ring.totalReservedBytes();
        StringBuilder sb = new StringBuilder();
        sb.append(String.format(Locale.ROOT,
            "GPU Instanced Items: frames=%d/%d groups_admitted=%d groups_fallback=%d submits_admitted=%d submits_fallback=%d "
                + "quads_eliminated=%d vertices_eliminated=%d expanded_bytes_avoided=%d instance_bytes_uploaded=%d draw_calls=%d%n",
            framesUsed, framesAttempted, groupsAdmitted, groupsFallback, submitsAdmitted, submitsFallback,
            quadsEliminated, verticesEliminated, expandedBytesAvoided, instanceBytesUploaded, instancedDrawCalls));
        sb.append(String.format(Locale.ROOT,
            "  Cache: entries=%d uploads=%d hits=%d misses=%d evictions=%d static_gpu_bytes=%d ring_active_bytes=%d "
                + "ring_retired_bytes=%d total_gpu_bytes=%d peak_static=%d peak_ring=%d oldest_fence_age=%d%n",
            meshCache.entryCount(), meshCache.uploads(), meshCache.hits(), meshCache.misses(), meshCache.evictions(),
            meshCache.staticGpuBytes(), ring.activeBufferBytes(), ring.retiredBytes(), totalGpuBytes,
            meshCache.peakStaticBytes(), ring.peakCombinedBytes(), ring.oldestFenceAgeFrames()));
        if (gpuProfiler.readySamples() > 0 || gpuProfiler.droppedSamples() > 0) {
            sb.append(String.format(Locale.ROOT,
                "  GPU timestamps: samples=%d dropped=%d mean_us=%.2f min_us=%.2f max_us=%.2f%n",
                gpuProfiler.readySamples(), gpuProfiler.droppedSamples(),
                gpuProfiler.meanMicros(), gpuProfiler.minMicros(), gpuProfiler.maxMicros()));
        }
        if (!fallbacks.isEmpty()) sb.append("  Fallbacks: ").append(fallbacks).append('\n');
        if (!meshRejects.isEmpty()) sb.append("  Mesh rejects: ").append(meshRejects).append('\n');

        framesAttempted = framesUsed = groupsAdmitted = groupsFallback = 0L;
        submitsAdmitted = submitsFallback = quadsEliminated = verticesEliminated = 0L;
        expandedBytesAvoided = instanceBytesUploaded = instancedDrawCalls = 0L;
        fallbacks.clear();
        meshRejects.clear();
        gpuProfiler.resetCounters();
        return sb.toString();
    }

    public long submitsAdmitted() { return submitsAdmitted; }
    public long submitsFallback() { return submitsFallback; }
    public long quadsEliminated() { return quadsEliminated; }
    public long verticesEliminated() { return verticesEliminated; }
    public long expandedBytesAvoided() { return expandedBytesAvoided; }
    public long instanceBytesUploaded() { return instanceBytesUploaded; }
    public long instancedDrawCalls() { return instancedDrawCalls; }
    public boolean disabledByError() { return disabledByError; }
    public String fallbackSummary() { return fallbacks.isEmpty() ? "none" : fallbacks.toString(); }

    @Override
    public void close() {
        finishFrame();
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
