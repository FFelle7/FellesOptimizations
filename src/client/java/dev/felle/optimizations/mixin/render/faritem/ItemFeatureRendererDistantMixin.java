package dev.felle.optimizations.mixin.render.faritem;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import java.util.List;
import dev.felle.optimizations.render.ItemFaces;
import net.minecraft.client.renderer.feature.ItemFeatureRenderer;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Distant flat items keep only their front and back quads (VISUAL tier, off by default). */
@Mixin(ItemFeatureRenderer.class)
public abstract class ItemFeatureRendererDistantMixin {
    @ModifyExpressionValue(method = "prepareMainSubmit", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/renderer/feature/ItemFeatureRenderer$Submit;quads()Ljava/util/List;"))
    private List<BakedQuad> fellesopt$distantQuads(List<BakedQuad> quads, ItemFeatureRenderer.Submit submit) {
        return ItemFaces.distantQuads(submit, quads);
    }
}
