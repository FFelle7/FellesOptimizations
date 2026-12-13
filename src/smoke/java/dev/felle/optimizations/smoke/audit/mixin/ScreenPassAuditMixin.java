package dev.felle.optimizations.smoke.audit.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.felle.optimizations.smoke.audit.HumanoidRenderAudit;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(GameRenderer.class)
abstract class ScreenPassAuditMixin {
    @WrapOperation(method = "renderItemInHand", at = @At(value = "INVOKE", target =
        "Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher;prepareFrame(Lnet/minecraft/client/renderer/SubmitNodeStorage;)Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;"))
    private FeatureRenderDispatcher.PreparedFrame fellesopt$auditHandPreparation(
        FeatureRenderDispatcher dispatcher, SubmitNodeStorage storage, Operation<FeatureRenderDispatcher.PreparedFrame> original
    ) {
        return fellesopt$prepare(HumanoidRenderAudit.Pass.HAND, dispatcher, storage, original);
    }

    @WrapOperation(method = "render3dHud", at = @At(value = "INVOKE", target =
        "Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher;prepareFrame(Lnet/minecraft/client/renderer/SubmitNodeStorage;)Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;"))
    private FeatureRenderDispatcher.PreparedFrame fellesopt$auditScreenPreparation(
        FeatureRenderDispatcher dispatcher, SubmitNodeStorage storage, Operation<FeatureRenderDispatcher.PreparedFrame> original
    ) {
        return fellesopt$prepare(HumanoidRenderAudit.Pass.SCREEN, dispatcher, storage, original);
    }

    private static FeatureRenderDispatcher.PreparedFrame fellesopt$prepare(
        HumanoidRenderAudit.Pass pass, FeatureRenderDispatcher dispatcher, SubmitNodeStorage storage,
        Operation<FeatureRenderDispatcher.PreparedFrame> original
    ) {
        var previous = HumanoidRenderAudit.identifyNextPass(pass);
        try {
            return original.call(dispatcher, storage);
        } finally {
            HumanoidRenderAudit.identifyNextPass(previous);
        }
    }
}
