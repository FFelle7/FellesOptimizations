package dev.felle.optimizations.render.gpu;

import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import java.nio.ByteBuffer;

/**
 * Internal bridge implemented on RenderPearl's {@code FrontendRenderPass} and {@code GlRenderPass}
 * allowing Sodium's {@code DefaultChunkRenderer} to pack and upload all visible terrain regions'
 * 20-byte push constants in a single {@code TransientMemory.uploadGpu} call per pass, then bind
 * aligned {@link GpuBufferSlice} views per region without interleaved map/unmap driver stalls.
 */
public interface BatchedPushConstantsPass {
    /** Returns the backend's {@code minUniformOffsetAlignment}, or {@code <= 0} if unsupported. */
    int fellesopt$minUniformOffsetAlignment();

    /** Uploads a pre-packed direct buffer of aligned push-constant records, or returns {@code null} on fallback. */
    GpuBufferSlice fellesopt$uploadBatchedPushConstants(ByteBuffer packed, long alignment);

    /** Binds a pre-uploaded slice from {@link #fellesopt$uploadBatchedPushConstants} as the active push constants. */
    void fellesopt$bindPushConstantSlice(GpuBufferSlice slice, int expectedSize);
}
