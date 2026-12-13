package dev.felle.optimizations.mixin.render.emptycube;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.felle.optimizations.render.CubeCulling;
import java.util.List;
import java.util.Map;
import net.minecraft.client.model.geom.ModelPart;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

/** Skips cubes whose texture is fully transparent (they would draw nothing). */
@Mixin(ModelPart.class)
public abstract class ModelPartEmptyCubeMixin {
    @Shadow @Final private List<ModelPart.Cube> cubes;
    @Shadow @Final private Map<String, ModelPart> children;

    /** Skin overlays are usually single-cube leaves. Skip the part before vanilla pushes and rotates its pose. */
    @ModifyExpressionValue(method = "render(Lcom/mojang/blaze3d/vertex/PoseStack;Lcom/mojang/blaze3d/vertex/VertexConsumer;III)V",
        at = @At(value = "FIELD", target = "Lnet/minecraft/client/model/geom/ModelPart;visible:Z"))
    private boolean fellesopt$visibleLeaf(boolean visible) {
        return visible && !(children.isEmpty() && cubes.size() == 1 && CubeCulling.skipEmpty(cubes.getFirst()));
    }

    @WrapWithCondition(method = "compile", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/model/geom/ModelPart$Cube;compile(Lcom/mojang/blaze3d/vertex/PoseStack$Pose;Lcom/mojang/blaze3d/vertex/VertexConsumer;III)V"))
    private boolean fellesopt$drawCube(ModelPart.Cube cube, PoseStack.Pose pose, VertexConsumer builder, int light, int overlay, int color) {
        return !CubeCulling.skipEmpty(cube);
    }
}
