package dev.felle.optimizations.mixin.render.cubeface;

import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.felle.optimizations.render.CubeCulling;
import net.minecraft.client.model.geom.ModelPart;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Computes which faces of each cube face the camera and hands that mask to Sodium's cuboid writer for the duration of
 * this one cube (see {@code SodiumCuboidFaceMixin}).
 *
 * <p>Uses non-cancellable {@code @Inject} hooks instead of {@code @WrapOperation} so zero {@code Object[]} varargs
 * or boxed primitive arrays are allocated per cube compile (saving ~425 MiB/min of render-thread garbage even when
 * {@code model_backface_culling} is disabled).
 */
@Mixin(ModelPart.class)
public abstract class ModelPartFaceMaskMixin {
    @Inject(method = "compile", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/model/geom/ModelPart$Cube;compile(Lcom/mojang/blaze3d/vertex/PoseStack$Pose;Lcom/mojang/blaze3d/vertex/VertexConsumer;III)V",
        shift = At.Shift.BEFORE))
    private void fellesopt$beforeCubeCompile(PoseStack.Pose pose, VertexConsumer builder, int light, int overlay, int color,
                                             CallbackInfo ci, @Local ModelPart.Cube cube) {
        if (!CubeCulling.cullingActive()) return;
        CubeCulling.faceMask = CubeCulling.visibleFaces(cube, pose);
    }

    @Inject(method = "compile", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/model/geom/ModelPart$Cube;compile(Lcom/mojang/blaze3d/vertex/PoseStack$Pose;Lcom/mojang/blaze3d/vertex/VertexConsumer;III)V",
        shift = At.Shift.AFTER))
    private void fellesopt$afterCubeCompile(PoseStack.Pose pose, VertexConsumer builder, int light, int overlay, int color,
                                            CallbackInfo ci) {
        if (CubeCulling.faceMask != CubeCulling.ALL_FACES) {
            CubeCulling.faceMask = CubeCulling.ALL_FACES;
        }
    }

    @Inject(method = "compile", at = @At("RETURN"))
    private void fellesopt$resetFaceMask(PoseStack.Pose pose, VertexConsumer builder, int light, int overlay, int color,
                                         CallbackInfo ci) {
        if (CubeCulling.faceMask != CubeCulling.ALL_FACES) {
            CubeCulling.faceMask = CubeCulling.ALL_FACES;
        }
    }
}
