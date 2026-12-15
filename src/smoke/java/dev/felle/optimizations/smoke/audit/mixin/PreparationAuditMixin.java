package dev.felle.optimizations.smoke.audit.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.felle.optimizations.smoke.audit.HumanoidRenderAudit;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(FeatureRenderDispatcher.class)
abstract class PreparationAuditMixin {
    @WrapMethod(method = "prepareFrame")
    private FeatureRenderDispatcher.PreparedFrame fellesopt$auditPreparation(
        SubmitNodeStorage storage, Operation<FeatureRenderDispatcher.PreparedFrame> original
    ) {
        var previous = HumanoidRenderAudit.beginPreparation();
        long start = System.nanoTime();
        try {
            return original.call(storage);
        } finally {
            HumanoidRenderAudit.endPreparation(previous, System.nanoTime() - start);
        }
    }
}
