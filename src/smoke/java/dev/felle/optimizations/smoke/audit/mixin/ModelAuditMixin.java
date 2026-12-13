package dev.felle.optimizations.smoke.audit.mixin;

import dev.felle.optimizations.smoke.audit.HumanoidRenderAudit;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.model.Model;
import net.minecraft.client.renderer.feature.FeatureFrameContext;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import java.util.List;

@Mixin(ModelFeatureRenderer.class)
abstract class ModelAuditMixin {
    @WrapMethod(method = "prepareModel")
    private void fellesopt$auditModel(ModelFeatureRenderer.Submit<?> submit, Operation<Void> original) {
        int previous = HumanoidRenderAudit.model(submit);
        long start = System.nanoTime();
        try {
            original.call(submit);
        } finally {
            HumanoidRenderAudit.endModel(previous, System.nanoTime() - start);
        }
    }

    @WrapOperation(method = "prepareModel", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/model/Model;setupAnim(Ljava/lang/Object;)V"))
    private void fellesopt$auditSetup(Model<?> model, Object state, Operation<Void> original) {
        long start = System.nanoTime();
        try {
            original.call(model, state);
        } finally {
            HumanoidRenderAudit.poseSetup(model, state, System.nanoTime() - start);
        }
    }

    @WrapMethod(method = "buildGroup")
    private void fellesopt$auditGroup(FeatureFrameContext context, List<ModelFeatureRenderer.Submit<?>> submits, Operation<Void> original) {
        long start = System.nanoTime();
        try {
            original.call(context, submits);
        } finally {
            HumanoidRenderAudit.group(System.nanoTime() - start);
        }
    }
}
