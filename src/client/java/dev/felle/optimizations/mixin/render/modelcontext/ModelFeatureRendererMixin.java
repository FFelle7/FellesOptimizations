package dev.felle.optimizations.mixin.render.modelcontext;

import dev.felle.optimizations.render.ModelContext;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Brackets each model submission so the cube hooks know its texture, tint and pass. */
@Mixin(ModelFeatureRenderer.class)
public abstract class ModelFeatureRendererMixin {
    @Inject(method = "prepareModel", at = @At("HEAD"))
    private void fellesopt$beginModel(ModelFeatureRenderer.Submit<?> submit, CallbackInfo ci) {
        ModelContext.begin(submit);
    }

    @Inject(method = "prepareModel", at = @At("RETURN"))
    private void fellesopt$endModel(ModelFeatureRenderer.Submit<?> submit, CallbackInfo ci) {
        ModelContext.end();
    }
}
