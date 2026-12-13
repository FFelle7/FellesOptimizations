package dev.felle.optimizations.smoke.audit.mixin;

import dev.felle.optimizations.smoke.audit.HumanoidRenderAudit;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.model.geom.ModelPart;
import java.util.List;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ModelPart.class)
abstract class PartAuditMixin {
    @Shadow @Final private List<ModelPart.Cube> cubes;

    @Inject(method = "render(Lcom/mojang/blaze3d/vertex/PoseStack;Lcom/mojang/blaze3d/vertex/VertexConsumer;III)V", at = @At("HEAD"))
    private void fellesopt$auditPart(PoseStack pose, VertexConsumer consumer, int light, int overlay, int color, CallbackInfo ci) {
        HumanoidRenderAudit.part();
    }

    @Inject(method = "translateAndRotate", at = @At("HEAD"))
    private void fellesopt$auditTransform(PoseStack pose, CallbackInfo ci) { HumanoidRenderAudit.transform(); }

    @Inject(method = "compile", at = @At("HEAD"))
    private void fellesopt$auditCompile(PoseStack.Pose pose, VertexConsumer consumer, int light, int overlay, int color, CallbackInfo ci) {
        HumanoidRenderAudit.compile(cubes.size());
    }
}
