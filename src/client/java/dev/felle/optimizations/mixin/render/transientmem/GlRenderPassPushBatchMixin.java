package dev.felle.optimizations.mixin.render.transientmem;

import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.backend.api.RenderPassBackend;
import dev.felle.optimizations.render.gpu.BatchedPushConstantsPass;
import java.nio.ByteBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/**
 * Exposes single-upload batched push-constant binding on RenderPearl's {@code GlRenderPass}
 * using only public RenderPearl APIs (no package-private field linkage or access wideners).
 */
@Mixin(targets = "com.mojang.renderpearl.backend.opengl.GlRenderPass", remap = false)
public abstract class GlRenderPassPushBatchMixin implements BatchedPushConstantsPass {
    @Shadow protected GpuBufferSlice pushConstants;
    @Shadow protected boolean pushConstantsDirty;

    @Override
    public int fellesopt$minUniformOffsetAlignment() {
        return -1;
    }

    @Override
    public GpuBufferSlice fellesopt$uploadBatchedPushConstants(ByteBuffer packed, long alignment) {
        ((RenderPassBackend) (Object) this).pushConstants(packed);
        return this.pushConstants;
    }

    @Override
    public void fellesopt$bindPushConstantSlice(GpuBufferSlice slice, int expectedSize) {
        this.pushConstants = slice;
        this.pushConstantsDirty = true;
    }
}
