package dev.felle.optimizations.mixin.render.gpuitem;

import dev.felle.optimizations.compat.IrisCompat;
import dev.felle.optimizations.render.gpu.GpuDispatcherScope;
import dev.felle.optimizations.render.gpu.GpuItemPhaseContext;
import dev.felle.optimizations.render.gpu.GpuLane;
import java.util.List;
import java.util.Map;
import net.minecraft.client.renderer.SubmitNodeCollection;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.feature.FeatureFrameContext;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.feature.ItemFeatureRenderer;
import net.minecraft.client.renderer.feature.phase.FeatureRenderPhase;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Records which {@link ItemFeatureRenderer} group indices originated from {@link SubmitNodeCollection#solid} right
 * after phase sorting and before feature preparation begins.
 */
@Mixin(FeatureRenderDispatcher.class)
abstract class FeatureRenderDispatcherGpuItemMixin {
    @Shadow @Final private FeatureRenderDispatcher.PreparedFrame preparedFrame;

    @Inject(method = "prepareFrameWithContext", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/renderer/SubmitNodeStorage;drainPhases(Ljava/util/function/Consumer;)V",
        shift = At.Shift.AFTER))
    private void fellesopt$markSolidItemGroups(FeatureFrameContext ctx, SubmitNodeStorage storage,
                                               CallbackInfoReturnable<FeatureRenderDispatcher.PreparedFrame> cir) {
        GpuLane lane = GpuDispatcherScope.activeLane();
        if (lane == null) {
            return;
        }
        GpuItemPhaseContext.beginFrame();
        if (IrisCompat.instancingBlocked(lane)) {
            return;
        }
        // The context was reset above. An empty pass still has a valid, empty phase classification.
        if (GpuDispatcherScope.LAZY_GEAR && lane == GpuLane.MAIN
                && (Object) this.preparedFrame instanceof dev.felle.optimizations.mixin.render.gpuitem.PreparedFeatureAccessor index
                && GpuDispatcherScope.skipPhaseWalk(index.fellesopt$groupsByFeature(), ItemFeatureRenderer.TYPE, false)) {
            GpuItemPhaseContext.markReady();
            return;
        }
        Map<FeatureRenderPhase<?>, List<?>> byPhase = ((PreparedFrameAccessor) (Object) this.preparedFrame).fellesopt$groupsByPhase();
        for (SubmitNodeCollection collection : storage.getSubmitsPerOrder().values()) {
            List<?> groups = byPhase.get(collection.solid);
            if (groups == null || groups.isEmpty()) continue;
            for (int i = 0; i < groups.size(); i++) {
                PreparedGroupAccessor g = (PreparedGroupAccessor) groups.get(i);
                if (g.fellesopt$featureType() == ItemFeatureRenderer.TYPE) {
                    GpuItemPhaseContext.markSolidItemGroup(g.fellesopt$featureGroupIndex());
                }
            }
        }
        GpuItemPhaseContext.markReady();
    }
}
