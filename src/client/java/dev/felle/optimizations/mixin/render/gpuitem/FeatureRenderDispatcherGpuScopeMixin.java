package dev.felle.optimizations.mixin.render.gpuitem;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.felle.optimizations.render.gpu.GpuDispatcherScope;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.feature.FeatureFrameContext;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Scopes GPU instanced preparation strictly to {@code Minecraft.getInstance().gameRenderer.featureRenderDispatcher()},
 * isolating auxiliary dispatchers such as FellesVisuals' {@code EntitySunShadows} and {@code EntityReflections}.
 */
@Mixin(FeatureRenderDispatcher.class)
abstract class FeatureRenderDispatcherGpuScopeMixin {
    @WrapMethod(method = "prepareFrameWithContext")
    private FeatureRenderDispatcher.PreparedFrame fellesopt$scopeGpuDispatcher(
        FeatureFrameContext ctx, SubmitNodeStorage storage,
        Operation<FeatureRenderDispatcher.PreparedFrame> original) {
        GpuDispatcherScope.enterPrepare((FeatureRenderDispatcher) (Object) this);
        try {
            return original.call(ctx, storage);
        } finally {
            GpuDispatcherScope.exitPrepare();
        }
    }
}
