package dev.felle.optimizations.smoke.audit.mixin;

import com.mojang.blaze3d.vertex.MeshData;
import dev.felle.optimizations.smoke.audit.HumanoidRenderAudit;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = "net.minecraft.client.renderer.StagedVertexBuffer$Draw")
abstract class StagedDrawAuditMixin {
    @Inject(method = "append", at = @At("HEAD"))
    private void fellesopt$auditVertices(MeshData mesh, CallbackInfo ci) {
        HumanoidRenderAudit.stagedVertices(mesh.drawState().vertexCount());
    }
}
