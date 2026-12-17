package dev.felle.optimizations.mixin.render.transientmem;

import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.device.DeviceLimits;
import com.mojang.renderpearl.backend.api.RenderPassBackend;
import com.mojang.renderpearl.frontend.FrontendRenderPass;
import com.mojang.renderpearl.frontend.FrontendRenderPipeline;
import dev.felle.optimizations.render.gpu.BatchedPushConstantsPass;
import java.nio.ByteBuffer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/**
 * Bridges {@link BatchedPushConstantsPass} through {@link FrontendRenderPass} while preserving
 * its exact pipeline-bound and push-constant-size validation invariants.
 */
@Mixin(value = FrontendRenderPass.class, remap = false)
public abstract class FrontendRenderPassPushBatchMixin implements BatchedPushConstantsPass {
    @Shadow @Final private RenderPassBackend backend;
    @Shadow @Final private DeviceLimits deviceLimits;
    @Shadow private FrontendRenderPipeline boundPipeline;
    @Shadow private boolean constantsPushed;

    @Override
    public int fellesopt$minUniformOffsetAlignment() {
        return this.backend instanceof BatchedPushConstantsPass && this.deviceLimits != null
                ? this.deviceLimits.minUniformOffsetAlignment()
                : -1;
    }

    @Override
    public GpuBufferSlice fellesopt$uploadBatchedPushConstants(ByteBuffer packed, long alignment) {
        if (this.boundPipeline == null || !(this.backend instanceof BatchedPushConstantsPass batch)) {
            return null;
        }
        return batch.fellesopt$uploadBatchedPushConstants(packed, alignment);
    }

    @Override
    public void fellesopt$bindPushConstantSlice(GpuBufferSlice slice, int expectedSize) {
        if (this.boundPipeline == null) {
            throw new IllegalStateException("Must bind pipeline before pushing constants");
        }
        if (expectedSize < this.boundPipeline.pushConstantSize()) {
            throw new IllegalArgumentException("Not enough values for push constant range");
        }
        this.constantsPushed = true;
        ((BatchedPushConstantsPass) this.backend).fellesopt$bindPushConstantSlice(slice, expectedSize);
    }
}
