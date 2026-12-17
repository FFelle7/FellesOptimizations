package dev.felle.optimizations.mixin.render.transientmem;

import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.textures.GpuSampler;
import dev.felle.optimizations.render.gpu.BatchedPushConstantsPass;
import dev.felle.optimizations.render.gpu.TransientMemoryPool;
import java.nio.ByteBuffer;
import java.util.Iterator;
import net.caffeinemc.mods.sodium.client.gpu.device.batch.MultiDrawBatch;
import net.caffeinemc.mods.sodium.client.render.chunk.ChunkRenderMatrices;
import net.caffeinemc.mods.sodium.client.render.chunk.lists.ChunkRenderList;
import net.caffeinemc.mods.sodium.client.render.chunk.lists.ChunkRenderListIterable;
import net.caffeinemc.mods.sodium.client.render.chunk.region.RenderRegion;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.TerrainRenderPass;
import net.caffeinemc.mods.sodium.client.render.viewport.CameraTransform;
import net.caffeinemc.mods.sodium.client.util.FogParameters;
import net.minecraft.client.renderer.oit.OitStage;
import org.lwjgl.system.MemoryUtil;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Eliminates interleaved per-region {@code glMapNamedBufferRange}/{@code glUnmapNamedBuffer} stalls
 * in Sodium's {@code DefaultChunkRenderer.render} on portable {@code GlTransientMemory$Fallback}
 * backends without adding staging or padding overhead to persistent-mapped paths.
 *
 * <p>Packs all non-empty visible regions' 20-byte push constants densely (zero padding) into one
 * tiny L1-resident staging buffer, then issues a single strided {@code Fallback} upload that maps
 * once and scatters only the 20-byte records at {@code minUniformOffsetAlignment} stride.
 */
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.DefaultChunkRenderer", remap = false)
public abstract class DefaultChunkRendererPushBatchMixin {
    @Unique private static final int RECORD_SIZE = 20;
    /** 256 KiB GPU slice limit stays below RenderPearl's 512 KiB transient block size (1,024 regions at 256 B stride). */
    @Unique private static final int MAX_GPU_BATCH_BYTES = 256 * 1024;
    /** Dense 20 B staging buffer: 256 regions fit in 5,120 bytes (L1-resident). */
    @Unique private static final int INITIAL_STAGING_BYTES = 8192;

    @Unique private ByteBuffer fellesopt$staging;
    @Unique private int[] fellesopt$regionIds = new int[128];
    @Unique private GpuBufferSlice fellesopt$batchSlice;
    @Unique private int fellesopt$batchStride;
    @Unique private int fellesopt$batchCount;
    @Unique private int fellesopt$batchIndex;

    @Inject(method = "render", at = @At("HEAD"), remap = false)
    private void fellesopt$resetBatch(
            ChunkRenderMatrices matrices, ChunkRenderListIterable renderLists, TerrainRenderPass pass,
            CameraTransform camera, FogParameters fog, boolean translucentSorting,
            RenderPass renderPass, GpuSampler sampler, GpuBufferSlice globals,
            com.mojang.renderpearl.api.buffers.GpuBuffer sectionTimeInfo, OitStage oitStage,
            CallbackInfo ci) {
        this.fellesopt$batchSlice = null;
        this.fellesopt$batchCount = 0;
        this.fellesopt$batchIndex = 0;
    }

    @Inject(
            method = "render",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/mojang/renderpearl/api/commands/RenderPass;setPipeline(Lcom/mojang/renderpearl/api/pipeline/CompiledRenderPipeline;)V",
                    shift = At.Shift.AFTER),
            remap = false)
    private void fellesopt$preparePushConstantBatch(
            ChunkRenderMatrices matrices, ChunkRenderListIterable renderLists, TerrainRenderPass pass,
            CameraTransform camera, FogParameters fog, boolean translucentSorting,
            RenderPass renderPass, GpuSampler sampler, GpuBufferSlice globals,
            com.mojang.renderpearl.api.buffers.GpuBuffer sectionTimeInfo, OitStage oitStage,
            CallbackInfo ci) {
        // PersistentMapping already writes 20 B directly to coherent VRAM with zero map/unmap overhead.
        if (!TransientMemoryPool.hasActiveFallback() || !(renderPass instanceof BatchedPushConstantsPass batchPass)) {
            return;
        }
        int align = batchPass.fellesopt$minUniformOffsetAlignment();
        int stride = TransientMemoryPool.alignRecordStride(RECORD_SIZE, align);
        if (stride <= 0) {
            return;
        }
        int maxRegions = (MAX_GPU_BATCH_BYTES - RECORD_SIZE) / stride + 1;
        if (maxRegions < 2) {
            return;
        }

        ByteBuffer staging = this.fellesopt$staging;
        if (staging == null) {
            staging = MemoryUtil.memAlloc(INITIAL_STAGING_BYTES);
            this.fellesopt$staging = staging;
        }
        long baseAddr = MemoryUtil.memAddress(staging);
        int cap = staging.capacity();
        int[] ids = this.fellesopt$regionIds;

        long nowMs = System.currentTimeMillis();
        int camIntX = camera.intX;
        int camIntY = camera.intY;
        int camIntZ = camera.intZ;
        float camFracX = camera.fracX;
        float camFracY = camera.fracY;
        float camFracZ = camera.fracZ;

        int written = 0;
        Iterator<ChunkRenderList> it = renderLists.iterator(pass.isTranslucent());
        while (it.hasNext()) {
            RenderRegion region = it.next().getRegion();
            if (region.getStorage(pass) == null || region.getResources() == null) {
                continue;
            }
            MultiDrawBatch batch = region.getCachedBatch(pass);
            if (batch == null || batch.isEmpty()) {
                continue;
            }
            if (written >= maxRegions) {
                return;
            }
            int needed = (written + 1) * RECORD_SIZE;
            if (needed > cap) {
                int newCap = Math.min(maxRegions * RECORD_SIZE, Math.max(needed, cap << 1));
                staging = MemoryUtil.memRealloc(staging, newCap);
                this.fellesopt$staging = staging;
                baseAddr = MemoryUtil.memAddress(staging);
                cap = staging.capacity();
            }
            if (written >= ids.length) {
                ids = java.util.Arrays.copyOf(ids, Math.max(written + 1, ids.length << 1));
                this.fellesopt$regionIds = ids;
            }
            long addr = baseAddr + (long) written * RECORD_SIZE;
            MemoryUtil.memPutFloat(addr, (float) (region.getOriginX() - camIntX) - camFracX);
            MemoryUtil.memPutFloat(addr + 4L, (float) (region.getOriginY() - camIntY) - camFracY);
            MemoryUtil.memPutFloat(addr + 8L, (float) (region.getOriginZ() - camIntZ) - camFracZ);
            MemoryUtil.memPutInt(addr + 12L, Math.toIntExact(nowMs - region.getCreationTime()));
            int id = region.getId();
            MemoryUtil.memPutInt(addr + 16L, id);
            ids[written] = id;
            written++;
        }
        if (written <= 1) {
            return;
        }

        int totalGpuBytes = (written - 1) * stride + RECORD_SIZE;
        staging.position(0).limit(written * RECORD_SIZE);
        GpuBufferSlice uploaded;
        TransientMemoryPool.beginStridedUpload(written, RECORD_SIZE, stride);
        try {
            uploaded = batchPass.fellesopt$uploadBatchedPushConstants(staging, align);
        } finally {
            TransientMemoryPool.clearStridedUpload();
        }
        if (uploaded != null && uploaded.length() >= totalGpuBytes) {
            this.fellesopt$batchSlice = uploaded;
            this.fellesopt$batchStride = stride;
            this.fellesopt$batchCount = written;
            this.fellesopt$batchIndex = 0;
            TransientMemoryPool.recordTerrainPushBatch(written);
        }
    }

    @Redirect(
            method = "render",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/mojang/renderpearl/api/commands/RenderPass;pushConstants(Ljava/nio/ByteBuffer;)V"),
            remap = false)
    private void fellesopt$bindBatchedPushConstants(RenderPass renderPass, ByteBuffer data) {
        GpuBufferSlice batchSlice = this.fellesopt$batchSlice;
        if (batchSlice == null) {
            renderPass.pushConstants(data);
            return;
        }
        int idx = this.fellesopt$batchIndex;
        if (idx < this.fellesopt$batchCount
                && renderPass instanceof BatchedPushConstantsPass batchPass
                && data.remaining() >= RECORD_SIZE
                && MemoryUtil.memGetInt(MemoryUtil.memAddress(data) + 16L) == this.fellesopt$regionIds[idx]) {
            this.fellesopt$batchIndex = idx + 1;
            batchPass.fellesopt$bindPushConstantSlice(
                    batchSlice.slice((long) idx * this.fellesopt$batchStride, RECORD_SIZE), RECORD_SIZE);
            return;
        }
        this.fellesopt$batchSlice = null;
        TransientMemoryPool.recordTerrainPushFallback();
        renderPass.pushConstants(data);
    }

    @Inject(method = "render", at = @At("RETURN"), remap = false)
    private void fellesopt$clearBatchSlice(
            ChunkRenderMatrices matrices, ChunkRenderListIterable renderLists, TerrainRenderPass pass,
            CameraTransform camera, FogParameters fog, boolean translucentSorting,
            RenderPass renderPass, GpuSampler sampler, GpuBufferSlice globals,
            com.mojang.renderpearl.api.buffers.GpuBuffer sectionTimeInfo, OitStage oitStage,
            CallbackInfo ci) {
        this.fellesopt$batchSlice = null;
        this.fellesopt$batchCount = 0;
        this.fellesopt$batchIndex = 0;
    }

    @Inject(method = "delete()V", at = @At("HEAD"), remap = false)
    private void fellesopt$freeStaging(CallbackInfo ci) {
        this.fellesopt$batchSlice = null;
        this.fellesopt$batchCount = 0;
        this.fellesopt$batchIndex = 0;
        ByteBuffer staging = this.fellesopt$staging;
        if (staging != null) {
            this.fellesopt$staging = null;
            MemoryUtil.memFree(staging);
        }
    }
}
