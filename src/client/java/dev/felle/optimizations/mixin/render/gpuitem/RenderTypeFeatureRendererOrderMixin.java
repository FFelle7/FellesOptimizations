package dev.felle.optimizations.mixin.render.gpuitem;

import dev.felle.optimizations.render.gpu.GpuDispatcherScope;
import dev.felle.optimizations.render.gpu.GpuItemPhaseContext;
import java.util.List;
import net.minecraft.client.renderer.feature.FeatureFrameContext;
import net.minecraft.client.renderer.feature.RenderTypeFeatureRenderer;
import net.minecraft.client.renderer.feature.submit.SubmitNode;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Propagates the exact {@code strictlyOrdered} parameter into {@link GpuItemPhaseContext} during {@code prepareGroup}. */
@Mixin(RenderTypeFeatureRenderer.class)
abstract class RenderTypeFeatureRendererOrderMixin<Submit extends SubmitNode> {
    @Inject(method = "prepareGroup", at = @At("HEAD"))
    private void fellesopt$recordOrder(FeatureFrameContext ctx, List<Submit> submits, boolean strictlyOrdered, CallbackInfo ci) {
        if (GpuDispatcherScope.activeLane() != null) {
            GpuItemPhaseContext.setStrictlyOrdered(strictlyOrdered);
        }
    }
}
