package dev.felle.optimizations.smoke.audit.mixin;

import dev.felle.optimizations.smoke.audit.HumanoidRenderAudit;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.QuadInstance;
import net.minecraft.client.renderer.feature.ItemFeatureRenderer;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(ItemFeatureRenderer.class)
abstract class ItemAuditMixin {
    @WrapMethod(method = "prepareMainSubmit")
    private void fellesopt$auditItem(ItemFeatureRenderer.Submit submit, Operation<Void> original) {
        var previous = HumanoidRenderAudit.beginItem(submit);
        long start = System.nanoTime();
        try {
            original.call(submit);
        } finally {
            HumanoidRenderAudit.endItem(previous, System.nanoTime() - start);
        }
    }

    @WrapOperation(method = "prepareMainSubmit", at = @At(value = "INVOKE", target =
        "Lnet/minecraft/client/renderer/feature/ItemFeatureRenderer;getVertexBuilder(Lnet/minecraft/client/renderer/rendertype/RenderType;)Lcom/mojang/blaze3d/vertex/VertexConsumer;"))
    private VertexConsumer fellesopt$auditActualWriter(ItemFeatureRenderer renderer, RenderType type, Operation<VertexConsumer> original) {
        HumanoidRenderAudit.itemWriter(type);
        return original.call(renderer, type);
    }

    @WrapOperation(method = "prepareMainSubmit", at = @At(value = "INVOKE", target =
        "Lcom/mojang/blaze3d/vertex/VertexConsumer;putBakedQuad(Lcom/mojang/blaze3d/vertex/PoseStack$Pose;Lnet/minecraft/client/resources/model/geometry/BakedQuad;Lcom/mojang/blaze3d/vertex/QuadInstance;)V"))
    private void fellesopt$auditOrdinaryWrite(VertexConsumer writer, PoseStack.Pose pose, BakedQuad quad,
                                              QuadInstance instance, Operation<Void> original) {
        // Generated meshes can carry tint index zero without a corresponding tint source.
        // The resolved vertex colors are the actual inputs to the writer.
        boolean white = instance.getColor(0) == -1 && instance.getColor(1) == -1
            && instance.getColor(2) == -1 && instance.getColor(3) == -1;
        original.call(writer, pose, quad, instance);
        HumanoidRenderAudit.ordinaryItemWrite(quad, white);
    }
}
