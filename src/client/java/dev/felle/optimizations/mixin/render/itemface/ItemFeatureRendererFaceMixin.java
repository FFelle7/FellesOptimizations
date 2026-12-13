package dev.felle.optimizations.mixin.render.itemface;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.sugar.Local;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.QuadInstance;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.felle.optimizations.render.ItemFaces;
import dev.felle.optimizations.render.ItemFacePlanes;
import net.minecraft.client.renderer.feature.ItemFeatureRenderer;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Skips item quads the GPU would discard for facing away from the camera (main item pass only, not outlines). */
@Mixin(ItemFeatureRenderer.class)
public abstract class ItemFeatureRendererFaceMixin {
    @Inject(method = "prepareMainSubmit", at = @At("HEAD"))
    private void fellesopt$prepare(ItemFeatureRenderer.Submit submit, CallbackInfo ci,
                                   @Share("facePlanes") LocalRef<ItemFacePlanes> planes) {
        planes.set(ItemFaces.prepare(submit));
    }

    @WrapWithCondition(method = "prepareMainSubmit", at = @At(value = "INVOKE",
        target = "Lcom/mojang/blaze3d/vertex/VertexConsumer;putBakedQuad(Lcom/mojang/blaze3d/vertex/PoseStack$Pose;Lnet/minecraft/client/resources/model/geometry/BakedQuad;Lcom/mojang/blaze3d/vertex/QuadInstance;)V"))
    private boolean fellesopt$drawQuad(VertexConsumer consumer, PoseStack.Pose pose, BakedQuad quad, QuadInstance instance,
                                       @Share("facePlanes") LocalRef<ItemFacePlanes> planes, @Local RenderType renderType) {
        return ItemFaces.draw(planes.get(), quad, renderType);
    }

    @WrapWithCondition(method = "prepareMainSubmit", at = @At(value = "INVOKE",
        target = "Lcom/mojang/blaze3d/vertex/VertexConsumer;putBakedQuadWithGlint(Lcom/mojang/blaze3d/vertex/PoseStack$Pose;Lnet/minecraft/client/resources/model/geometry/BakedQuad;Lcom/mojang/blaze3d/vertex/QuadInstance;Lcom/mojang/blaze3d/vertex/PoseStack$Pose;)V"))
    private boolean fellesopt$drawGlintQuad(VertexConsumer consumer, PoseStack.Pose pose, BakedQuad quad, QuadInstance instance, PoseStack.Pose decal,
                                            @Share("facePlanes") LocalRef<ItemFacePlanes> planes, @Local RenderType renderType) {
        return ItemFaces.draw(planes.get(), quad, renderType);
    }
}
