package dev.felle.optimizations.smoke.audit.mixin;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.device.GpuDevice;
import dev.felle.optimizations.smoke.audit.HumanoidRenderAudit;
import java.util.List;
import net.minecraft.client.renderer.StagedVertexBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(StagedVertexBuffer.class)
abstract class StagedUploadAuditMixin {
    @Inject(method = "uploadDrawsToBuffers", at = @At("HEAD"))
    private void fellesopt$auditStaging(GpuDevice device, List<?> draws, GpuBuffer vertex, GpuBuffer index,
                                      int vertexBytes, int indexBytes, CallbackInfo ci) {
        HumanoidRenderAudit.stagedUpload(vertexBytes, indexBytes);
    }
}
