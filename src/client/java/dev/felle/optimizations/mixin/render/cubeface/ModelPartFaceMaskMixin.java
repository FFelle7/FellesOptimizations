package dev.felle.optimizations.mixin.render.cubeface;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.felle.optimizations.render.CubeCulling;
import net.minecraft.client.model.geom.ModelPart;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Computes which faces of each cube face the camera and hands that mask to Sodium's cuboid writer for the duration of
 * this one cube (see {@code SodiumCuboidFaceMixin}).
 */
@Mixin(ModelPart.class)
public abstract class ModelPartFaceMaskMixin {
    @WrapOperation(method = "compile", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/model/geom/ModelPart$Cube;compile(Lcom/mojang/blaze3d/vertex/PoseStack$Pose;Lcom/mojang/blaze3d/vertex/VertexConsumer;III)V"))
    private void fellesopt$faceMask(ModelPart.Cube cube, PoseStack.Pose pose, VertexConsumer builder, int light, int overlay, int color,
                                    Operation<Void> original) {
        int mask = CubeCulling.visibleFaces(cube, pose);
        Integer boxedLight = CubeCulling.boxedLight(light);
        Integer boxedOverlay = CubeCulling.boxedOverlay(overlay);
        if (mask == CubeCulling.ALL_FACES) {
            original.call(cube, pose, builder, boxedLight, boxedOverlay, color);
            return;
        }
        CubeCulling.faceMask = mask;
        try {
            original.call(cube, pose, builder, boxedLight, boxedOverlay, color);
        } finally {
            CubeCulling.faceMask = CubeCulling.ALL_FACES;
        }
    }
}
