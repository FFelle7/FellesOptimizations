package dev.felle.optimizations.mixin.culling.entity;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.felle.optimizations.compat.IrisCompat;
import dev.felle.optimizations.core.Features;
import dev.felle.optimizations.culling.NameTagOnly;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** A culled entity whose name tag vanilla shows through walls submits only that name tag. */
@Mixin(EntityRenderDispatcher.class)
public abstract class EntityRenderDispatcherMixin {
    @Shadow
    public abstract <S extends EntityRenderState> EntityRenderer<?, ? super S> getRenderer(S entityRenderState);

    @Inject(method = "submit", at = @At("HEAD"), cancellable = true)
    private void fellesopt$nameTagOnly(EntityRenderState state, CameraRenderState camera, double x, double y, double z, PoseStack poseStack,
                                       SubmitNodeCollector collector, CallbackInfo ci) {
        if (!(state instanceof NameTagOnly marker) || !marker.fellesopt$nameTagOnly()) return;
        // Hidden from the camera says nothing about the sun or a mirror: sibling passes get the whole entity.
        if (IrisCompat.alternateEntityPass()) return;
        try {
            if (state.nameTag != null || state.scoreText != null) {
                EntityRenderer<?, ? super EntityRenderState> renderer = this.getRenderer(state);
                Vec3 offset = renderer.getRenderOffset(state);
                poseStack.pushPose();
                poseStack.translate(x + offset.x(), y + offset.y(), z + offset.z());
                ((EntityRendererInvoker) renderer).fellesopt$submitNameDisplay(state, poseStack, collector, camera);
                poseStack.popPose();
            }
            ci.cancel();
        } catch (Throwable t) {
            // Fall back to vanilla's full submit for this and every later entity.
            marker.fellesopt$setNameTagOnly(false);
            Features.ENTITY_CULLING.fail("name tag submit", t);
        }
    }
}
