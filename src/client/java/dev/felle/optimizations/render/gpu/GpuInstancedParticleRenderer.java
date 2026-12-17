package dev.felle.optimizations.render.gpu;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.textures.FilterMode;
import dev.felle.optimizations.compat.IrisCompat;
import dev.felle.optimizations.mixin.render.gpuparticle.QuadParticleRenderStateAccessor;
import dev.felle.optimizations.mixin.render.gpuparticle.QuadParticleStorageAccessor;
import dev.felle.optimizations.render.particle.DirectPackedParticleBridge;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.feature.FeatureFrameContext;
import net.minecraft.client.renderer.feature.QuadParticleFeatureRenderer;
import net.minecraft.client.renderer.oit.OitStage;
import net.minecraft.client.renderer.state.level.QuadParticleRenderState;
import net.minecraft.client.renderer.texture.AbstractTexture;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * GPU-expanded instanced billboard particle renderer (P2).
 *
 * <p>Replaces CPU quaternion corner expansion (4 Ãƒâ€” 28 B = 112 B/particle) with one 56-byte per-instance record copied
 * directly from {@link QuadParticleRenderState}'s primitive storage arrays and expanded on the GPU using a static
 * 4-corner unit quad (64 B) and 6-index buffer (12 B). Bounded to 3 Ãƒâ€” 2 MiB fenced ring slots (up to 37,449
 * particles/frame) with fail-closed fallback on OIT, Iris shaders, custom pipelines or ring pressure.
 */
public final class GpuInstancedParticleRenderer implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger("FellesOptimizationsGpuParticles");

    public static final int RING_SLOTS = 12;
    public static final long MAX_BYTES_PER_SLOT = 2L * 1024L * 1024L;
    public static final int MAX_PARTICLES_PER_FRAME = (int) (MAX_BYTES_PER_SLOT / InstancedParticlePipeline.INSTANCE_STRIDE);

    public static final class LayerDraw {
        final SingleQuadParticle.Layer layer;
        final AbstractTexture texture;
        final boolean translucent;
        final int instanceOffsetBytes;
        final int particleCount;

        LayerDraw(SingleQuadParticle.Layer layer, AbstractTexture texture, boolean translucent,
                  int instanceOffsetBytes, int particleCount) {
            this.layer = layer;
            this.texture = texture;
            this.translucent = translucent;
            this.instanceOffsetBytes = instanceOffsetBytes;
            this.particleCount = particleCount;
        }
    }

    public static final class PreparedParticleBatch {
        final long frameId;
        final List<LayerDraw> draws;
        final int totalParticles;

        PreparedParticleBatch(long frameId, List<LayerDraw> draws, int totalParticles) {
            this.frameId = frameId;
            this.draws = draws;
            this.totalParticles = totalParticles;
        }

        public int totalParticles() { return totalParticles; }
        public int drawCount() { return draws.size(); }
    }

    private static final GpuInstancedParticleRenderer INSTANCE = new GpuInstancedParticleRenderer();

    public static GpuInstancedParticleRenderer instance() {
        return INSTANCE;
    }

    private final FencedInstanceRing ring;
    private final int maxParticlesPerFrame;
    private final GpuTimestampProfiler gpuProfiler = new GpuTimestampProfiler();

    private GpuBuffer staticQuadVbo;
    private GpuBuffer staticQuadIbo;
    private ByteBuffer cpuStaging = ByteBuffer.allocateDirect(64 * 1024).order(ByteOrder.nativeOrder());

    private long currentFrameId;
    private int frameParticleCount;
    private FencedInstanceRing.Slot activeSlot;
    private boolean frameActive;
    private boolean frameUploaded;
    private boolean frameDrewAny;
    private boolean runtimeActive = true;
    private boolean disabledByError;
    private boolean allowTranslucent = !Boolean.getBoolean("fellesopt.gpuParticlesOpaqueOnly");
    private boolean gpuTimestampsEnabled = Boolean.getBoolean("fellesopt.gpuTimestamps");

    // Counters
    private long framesUsed;
    private long groupsAdmitted;
    private long groupsFallback;
    private long particlesExpandedOnGpu;
    private long expandedBytesAvoided;
    private long instanceBytesUploaded;
    private long drawCalls;

    private GpuInstancedParticleRenderer() {
        this(new FencedInstanceRing("fellesopt-part-inst",
            dev.felle.optimizations.core.HardwareCapabilityProfile.recommendedRingSlotsForSystem(6),
            dev.felle.optimizations.core.HardwareCapabilityProfile.recommendedMaxSlotBytesForSystem(MAX_BYTES_PER_SLOT)));
    }

    GpuInstancedParticleRenderer(FencedInstanceRing ring) {
        this.ring = ring;
        this.maxParticlesPerFrame = (int) (ring.maxBytesPerSlot() / InstancedParticlePipeline.INSTANCE_STRIDE);
    }

    public void setRuntimeActive(boolean active) { this.runtimeActive = active; }
    public boolean isRuntimeActive() { return runtimeActive; }
    public boolean canAcceptDirectPacked() {
        var hw = dev.felle.optimizations.core.HardwareCapabilityProfile.current();
        boolean hwAllowed = hw == null || hw.decision("gpu_instancing").tier() != dev.felle.optimizations.core.HardwareCapabilityProfile.FeatureTier.UNSUPPORTED_FALLBACK;
        return dev.felle.optimizations.core.ExperimentalFlags.directPackedParticleBridge()
            && runtimeActive && !disabledByError && hwAllowed && !IrisCompat.alternateEntityPass();
    }
    public void setAllowTranslucent(boolean allow) { this.allowTranslucent = allow; }
    public void setGpuTimestampsEnabled(boolean enabled) { this.gpuTimestampsEnabled = enabled; }
    public GpuTimestampProfiler gpuProfiler() { return gpuProfiler; }
    public FencedInstanceRing ring() { return ring; }

    public void beginFrame() {
        // Close an interrupted draw with its original frame id before polling the ring.
        // Extraction may already have registered packed particles for this new frame.
        // Retire the interrupted slot without clearing those newly extracted states.
        if (activeSlot != null) finishSlot();
        currentFrameId++;
        frameParticleCount = 0;
        frameUploaded = false;
        frameDrewAny = false;
        ring.poll(currentFrameId);
        gpuProfiler.pollReady();
        var hw = dev.felle.optimizations.core.HardwareCapabilityProfile.current();
        boolean hwAllowed = hw == null || hw.decision("gpu_instancing").tier() != dev.felle.optimizations.core.HardwareCapabilityProfile.FeatureTier.UNSUPPORTED_FALLBACK;
        frameActive = runtimeActive && !disabledByError && hwAllowed;
    }

    public static void drainDirectPending(List<QuadParticleFeatureRenderer.Submit> submits) {
        if (submits == null) return;
        for (int i = 0; i < submits.size(); i++) {
            QuadParticleFeatureRenderer.Submit s = submits.get(i);
            DirectPackedParticleBridge.drainIfPending(s.particles(), !s.translucent(), s.translucent());
        }
    }

    static boolean canBatch(List<QuadParticleFeatureRenderer.Submit> submits, boolean strictlyOrdered) {
        if (strictlyOrdered || submits == null || submits.isEmpty()) return false;
        boolean translucent = submits.getFirst().translucent();
        for (int i = 1; i < submits.size(); i++) {
            if (submits.get(i).translucent() != translucent) return false;
        }
        return true;
    }

    static boolean usable(CompiledRenderPipeline pipeline) {
        return pipeline != null && !pipeline.isClosed();
    }

    private static CompiledRenderPipeline pipeline(boolean translucent) {
        return translucent ? InstancedParticlePipeline.compiledTranslucentOrNull()
                : InstancedParticlePipeline.compiledOpaqueOrNull();
    }

    public PreparedParticleBatch prepareGroup(FeatureFrameContext ctx, List<QuadParticleFeatureRenderer.Submit> submits) {
        return prepareGroup(ctx, submits, false);
    }

    /** A rejected group must return all pending packed particles to vanilla before its isEmpty() check. */
    public PreparedParticleBatch prepareGroup(FeatureFrameContext ctx, List<QuadParticleFeatureRenderer.Submit> submits,
                                               boolean strictlyOrdered) {
        if (!frameActive || submits == null || submits.isEmpty()) {
            drainDirectPending(submits);
            return null;
        }
        if (!canBatch(submits, strictlyOrdered) || IrisCompat.alternateEntityPass()) {
            drainDirectPending(submits);
            groupsFallback++;
            return null;
        }
        boolean groupTranslucent = submits.getFirst().translucent();
        if ((groupTranslucent && (!allowTranslucent || ctx.options().improvedTransparency))
                || !usable(pipeline(groupTranslucent))) {
            drainDirectPending(submits);
            groupsFallback++;
            return null;
        }

        // Vanilla appends each submit's packed particles before the next submit's ordinary particles.
        // For multiple submits let their owning states establish that order before grouping by layer.
        if (submits.size() > 1) drainDirectPending(submits);
        SingleQuadParticle.Layer directLayer = groupTranslucent
            ? SingleQuadParticle.Layer.TRANSLUCENT
            : SingleQuadParticle.Layer.OPAQUE;
        DirectPackedParticleBridge.PendingSource direct = submits.size() == 1
                ? DirectPackedParticleBridge.get(submits.getFirst().particles()) : null;
        int directMaxParticles = direct == null ? 0 : direct.maxCountFor(groupTranslucent);

        // 26.3 draws a default-sized IdentityHashMap in entry order, including keys for empty layers.
        // Preserve the same insertion sequence, including identity collisions.
        IdentityHashMap<SingleQuadParticle.Layer, List<QuadParticleStorageAccessor>> byLayer = new IdentityHashMap<>();
        int groupParticles = 0;

        for (int i = 0; i < submits.size(); i++) {
            QuadParticleFeatureRenderer.Submit submit = submits.get(i);
            QuadParticleRenderState state = submit.particles();
            if (state.isEmpty() && directMaxParticles == 0) continue;
            Map<SingleQuadParticle.Layer, ?> storageMap = ((QuadParticleRenderStateAccessor) state).fellesopt$particles();
            for (var entry : storageMap.entrySet()) {
                SingleQuadParticle.Layer layer = entry.getKey();
                if (layer.translucent() != submit.translucent()) continue;
                QuadParticleStorageAccessor storage = (QuadParticleStorageAccessor) entry.getValue();
                int count = storage.fellesopt$currentParticleIndex();
                if (count == 0) {
                    if (!byLayer.containsKey(layer)) byLayer.put(layer, null);
                    continue;
                }

                // Require exact vanilla particle pipeline match.
                var expectedPipeline = layer.translucent()
                    ? RenderPipelines.TRANSLUCENT_PARTICLE
                    : RenderPipelines.OPAQUE_PARTICLE;
                if (layer.pipeline() != expectedPipeline || count < 0
                        || count > maxParticlesPerFrame - frameParticleCount - groupParticles - directMaxParticles) {
                    drainDirectPending(submits);
                    groupsFallback++;
                    return null;
                }
                List<QuadParticleStorageAccessor> list = byLayer.get(layer);
                if (list == null) {
                    list = new ArrayList<>(2);
                    byLayer.put(layer, list);
                }
                list.add(storage);
                groupParticles += count;
            }
            if (directMaxParticles > 0 && !byLayer.isEmpty() && !byLayer.containsKey(directLayer)) {
                // Inserting a new layer can change the state's HashMap iteration order.
                // Equal layer records with different identities are also ambiguous.
                drainDirectPending(submits);
                groupsFallback++;
                return null;
            }
        }

        int maxTotal = groupParticles + directMaxParticles;
        if (maxTotal == 0) {
            return null;
        }
        if (directMaxParticles < 0 || directMaxParticles > maxParticlesPerFrame - frameParticleCount - groupParticles) {
            drainDirectPending(submits);
            groupsFallback++;
            return null;
        }

        // Preflight: ensure static unit quad and reserve ring slot BEFORE skipping vanilla.
        ensureStaticQuad();
        if (staticQuadVbo == null || staticQuadIbo == null || staticQuadVbo.isClosed() || staticQuadIbo.isClosed()) {
            disabledByError = true;
            frameActive = false;
            drainDirectPending(submits);
            groupsFallback++;
            return null;
        }
        if (activeSlot == null) {
            activeSlot = ring.reserveFreeSlot(currentFrameId);
            if (activeSlot == null) {
                drainDirectPending(submits);
                groupsFallback++;
                return null;
            }
        }

        int neededBytes = (frameParticleCount + maxTotal) * InstancedParticlePipeline.INSTANCE_STRIDE;
        ensureStagingCapacity(neededBytes);

        if (directMaxParticles > 0 && byLayer.isEmpty()) byLayer.put(directLayer, null);

        List<LayerDraw> draws = new ArrayList<>(byLayer.size());
        int cursorBytes = frameParticleCount * InstancedParticlePipeline.INSTANCE_STRIDE;
        int actualGroupParticles = 0;

        for (SingleQuadParticle.Layer layer : byLayer.keySet()) {
            List<QuadParticleStorageAccessor> storages = byLayer.get(layer);
            int layerStartBytes = cursorBytes;
            int layerCount = 0;
            if (storages != null) {
                for (int s = 0; s < storages.size(); s++) {
                    QuadParticleStorageAccessor st = storages.get(s);
                    int count = st.fellesopt$currentParticleIndex();
                    float[] floats = st.fellesopt$floatValues();
                    int[] ints = st.fellesopt$intValues();
                    cursorBytes = packParticles(cpuStaging, cursorBytes, floats, ints, count);
                    layerCount += count;
                }
            }
            if (directMaxParticles > 0 && layer == directLayer) {
                int streamed = direct.streamToGpu(cpuStaging, cursorBytes, directMaxParticles, groupTranslucent);
                cursorBytes += streamed * InstancedParticlePipeline.INSTANCE_STRIDE;
                layerCount += streamed;
                DirectPackedParticleBridge.recordDirectStream(streamed);
            }
            if (layerCount > 0) {
                AbstractTexture texture = ctx.textureManager().getTexture(layer.textureAtlasLocation());
                draws.add(new LayerDraw(layer, texture, layer.translucent(), layerStartBytes, layerCount));
                actualGroupParticles += layerCount;
            }
        }

        if (actualGroupParticles == 0) {
            return null;
        }
        frameParticleCount += actualGroupParticles;
        groupsAdmitted++;
        particlesExpandedOnGpu += actualGroupParticles;
        expandedBytesAvoided += (long) actualGroupParticles * 112L;
        return new PreparedParticleBatch(currentFrameId, draws, actualGroupParticles);
    }

    public static int packParticles(ByteBuffer dst, int offsetBytes, float[] floats, int[] ints, int count) {
        int off = offsetBytes;
        for (int i = 0; i < count; i++) {
            int f = i * 12;
            int k = i * 2;
            // InstPos (12 B)
            dst.putFloat(off, floats[f]);
            dst.putFloat(off + 4, floats[f + 1]);
            dst.putFloat(off + 8, floats[f + 2]);
            // InstRot (16 B)
            dst.putFloat(off + 12, floats[f + 3]);
            dst.putFloat(off + 16, floats[f + 4]);
            dst.putFloat(off + 20, floats[f + 5]);
            dst.putFloat(off + 24, floats[f + 6]);
            // InstScale (4 B)
            dst.putFloat(off + 28, floats[f + 7]);
            // InstUVBounds (16 B): u0, u1, v0, v1
            dst.putFloat(off + 32, floats[f + 8]);
            dst.putFloat(off + 36, floats[f + 9]);
            dst.putFloat(off + 40, floats[f + 10]);
            dst.putFloat(off + 44, floats[f + 11]);
            // InstColor (4 B, ARGB -> ABGR for RGBA8_UNORM)
            dst.putInt(off + 48, GpuInstancedItemRenderer.argbToAbgr(ints[k]));
            // InstUV2 (4 B, packed light coords)
            dst.putInt(off + 52, ints[k + 1]);
            off += InstancedParticlePipeline.INSTANCE_STRIDE;
        }
        return off;
    }

    public boolean uploadFrame() {
        if (frameUploaded) return activeSlot != null;
        if (frameParticleCount <= 0 || activeSlot == null) return false;
        long bytes = (long) frameParticleCount * InstancedParticlePipeline.INSTANCE_STRIDE;
        try {
            if (!ring.ensureSlotCapacity(activeSlot, bytes)) {
                throw new IllegalStateException("Prepared particles lost their reserved instance slot");
            }
            ring.upload(activeSlot, cpuStaging, bytes);
        } catch (RuntimeException | Error failure) {
            // No draw was attempted. Preserve the engine failure, including fatal storage errors.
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

    public boolean executeBatch(FeatureFrameContext ctx, PreparedParticleBatch batch,
                                com.mojang.renderpearl.api.buffers.GpuBufferSlice dynamicTransforms,
                                OitStage oitStage, RenderPass pass) {
        if (batch == null || batch.draws.isEmpty() || oitStage != null) return false;
        if (batch.frameId != currentFrameId || !frameUploaded || activeSlot == null) return false;
        // The entire group was checked to use the same phase. Resolve the pipeline once
        // before any draw so a missing pipeline can never count as a successful batch.
        CompiledRenderPipeline compiled = pipeline(batch.draws.getFirst().translucent);
        if (!usable(compiled) || staticQuadVbo == null || staticQuadVbo.isClosed()
                || staticQuadIbo == null || staticQuadIbo.isClosed() || activeSlot.buffer().isClosed()) {
            disabledByError = true;
            LOG.error("Prepared particle resources became unavailable. Disabling instanced particles for this session.");
            return false;
        }

        boolean timed = gpuTimestampsEnabled && gpuProfiler.beginSpan(pass, currentFrameId);
        boolean pushed = false;
        try {
            pass.pushDebugGroup(() -> "FellesOpt GPU Instanced Particles");
            pushed = true;
            RenderSystem.bindDefaultUniforms(pass);
            pass.setUniform("DynamicTransforms", dynamicTransforms);
            pass.setUniform("Sampler2", ctx.lightmap(),
                RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));
            pass.setVertexBuffer(0, staticQuadVbo.slice());
            pass.setIndexBuffer(staticQuadIbo, IndexType.SHORT);

            GpuBuffer instanceBuf = activeSlot.buffer();
            for (int i = 0; i < batch.draws.size(); i++) {
                LayerDraw draw = batch.draws.get(i);
                pass.setPipeline(compiled);
                pass.setUniform("Sampler0", draw.texture.getTextureView(), draw.texture.getSampler());
                long sliceLen = (long) draw.particleCount * InstancedParticlePipeline.INSTANCE_STRIDE;
                pass.setVertexBuffer(1, instanceBuf.slice(draw.instanceOffsetBytes, sliceLen));
                // The driver can have consumed this slot even if the command throws.
                frameDrewAny = true;
                pass.drawIndexed(6, draw.particleCount, 0, 0, 0);
                drawCalls++;
            }
            pushed = false;
            pass.popDebugGroup();
            return true;
        } catch (Throwable t) {
            disabledByError = true;
            if (pushed) {
                try { pass.popDebugGroup(); }
                catch (Throwable cleanup) { if (cleanup != t) t.addSuppressed(cleanup); }
            }
            LOG.error("FellesOptimizations GPU instanced particles failed; disabling for this session", t);
            return false;
        } finally {
            if (timed) gpuProfiler.endSpan(pass);
        }
    }

    private void finishSlot() {
        if (activeSlot != null) {
            if (frameDrewAny) ring.commitAndFence(activeSlot, currentFrameId);
            else ring.abandon(activeSlot);
            activeSlot = null;
        }
    }

    public void finishFrame() {
        finishSlot();
        DirectPackedParticleBridge.clearFrame();
        frameActive = false;
    }

    private void ensureStaticQuad() {
        // A partially closed pair cannot be replaced while its ownership is uncertain.
        if (staticQuadVbo != null || staticQuadIbo != null) return;
        // Exact vanilla QuadParticleRenderState.renderRotatedQuad corner & UV order:
        // v0: ( 1, -1) -> (u1, v1)
        // v1: ( 1,  1) -> (u1, v0)
        // v2: (-1,  1) -> (u0, v0)
        // v3: (-1, -1) -> (u0, v1)
        ByteBuffer vbuf = ByteBuffer.allocateDirect(4 * InstancedParticlePipeline.STATIC_VERTEX_STRIDE)
            .order(ByteOrder.nativeOrder());
        vbuf.putFloat(1.0f).putFloat(-1.0f).putFloat(1.0f).putFloat(1.0f);
        vbuf.putFloat(1.0f).putFloat(1.0f).putFloat(1.0f).putFloat(0.0f);
        vbuf.putFloat(-1.0f).putFloat(1.0f).putFloat(0.0f).putFloat(0.0f);
        vbuf.putFloat(-1.0f).putFloat(-1.0f).putFloat(0.0f).putFloat(1.0f);
        vbuf.flip();

        ByteBuffer ibuf = ByteBuffer.allocateDirect(6 * 2).order(ByteOrder.nativeOrder());
        ibuf.putShort((short) 0).putShort((short) 1).putShort((short) 2)
            .putShort((short) 2).putShort((short) 3).putShort((short) 0);
        ibuf.flip();

        GpuDevice device = RenderSystem.getDevice();
        GpuBuffer vertices = Objects.requireNonNull(device.createBuffer(() -> "fellesopt-part-quad-vbo",
            GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_COPY_DST, vbuf), "Missing particle vertices");
        staticQuadIbo = completeQuad(vertices, () -> device.createBuffer(() -> "fellesopt-part-quad-ibo",
            GpuBuffer.USAGE_INDEX | GpuBuffer.USAGE_COPY_DST, ibuf));
        staticQuadVbo = vertices;
    }

    static GpuBuffer completeQuad(GpuBuffer vertices, Supplier<GpuBuffer> uploadIndices) {
        try {
            return Objects.requireNonNull(uploadIndices.get(), "Missing particle indices");
        } catch (RuntimeException | Error failure) {
            // The first half of the unit quad has never been submitted or published.
            try { if (!vertices.isClosed()) vertices.close(); }
            catch (RuntimeException | Error cleanup) { if (cleanup != failure) failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    private void ensureStagingCapacity(int bytes) {
        if (cpuStaging.capacity() >= bytes) return;
        int next = Math.min((int) ring.maxBytesPerSlot(), Math.max(bytes, cpuStaging.capacity() * 2));
        ByteBuffer bigger = ByteBuffer.allocateDirect(next).order(ByteOrder.nativeOrder());
        if (frameParticleCount > 0) {
            bigger.put(0, cpuStaging, 0, frameParticleCount * InstancedParticlePipeline.INSTANCE_STRIDE);
        }
        cpuStaging = bigger;
    }

    public String summaryAndReset() {
        StringBuilder sb = new StringBuilder();
        sb.append(String.format(Locale.ROOT,
            "GPU Instanced Particles: frames=%d groups_admitted=%d groups_fallback=%d particles=%d "
                + "direct_packed_bridge=%d fallback_drains=%d expanded_bytes_avoided=%d instance_bytes_uploaded=%d draw_calls=%d ring_bytes=%d%n",
            framesUsed, groupsAdmitted, groupsFallback, particlesExpandedOnGpu,
            DirectPackedParticleBridge.directParticles(), DirectPackedParticleBridge.fallbackDrains(),
            expandedBytesAvoided, instanceBytesUploaded, drawCalls, ring.totalReservedBytes()));
        if (gpuProfiler.readySamples() > 0 || gpuProfiler.droppedSamples() > 0) {
            sb.append(String.format(Locale.ROOT,
                "  GPU timestamps: samples=%d dropped=%d mean_us=%.2f min_us=%.2f max_us=%.2f%n",
                gpuProfiler.readySamples(), gpuProfiler.droppedSamples(),
                gpuProfiler.meanMicros(), gpuProfiler.minMicros(), gpuProfiler.maxMicros()));
        }
        framesUsed = groupsAdmitted = groupsFallback = particlesExpandedOnGpu = 0L;
        expandedBytesAvoided = instanceBytesUploaded = drawCalls = 0L;
        gpuProfiler.resetCounters();
        return sb.toString();
    }

    public long particlesExpandedOnGpu() { return particlesExpandedOnGpu; }
    public long expandedBytesAvoided() { return expandedBytesAvoided; }
    public long instanceBytesUploaded() { return instanceBytesUploaded; }
    public boolean disabledByError() { return disabledByError; }
    public long drawCalls() { return drawCalls; }

    @Override
    public void close() {
        finishFrame();
        if (staticQuadVbo != null && !staticQuadVbo.isClosed()) staticQuadVbo.close();
        if (staticQuadIbo != null && !staticQuadIbo.isClosed()) staticQuadIbo.close();
        staticQuadVbo = null;
        staticQuadIbo = null;
        ring.close();
        gpuProfiler.close();
    }

    public static void shutdown() {
        INSTANCE.close();
    }
}
