package dev.felle.optimizations.mixin.culling.signtext;

import dev.felle.optimizations.culling.SignTextCulling;
import net.minecraft.client.renderer.blockentity.AbstractSignRenderer;
import net.minecraft.client.renderer.blockentity.state.SignRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Drops the sign text on the side the camera cannot see, after vanilla filled in both sides. */
@Mixin(AbstractSignRenderer.class)
public abstract class SignTextSideMixin {
    @Inject(method = "extractRenderState(Lnet/minecraft/world/level/block/entity/SignBlockEntity;Lnet/minecraft/client/renderer/blockentity/state/SignRenderState;FLnet/minecraft/world/phys/Vec3;Lnet/minecraft/client/renderer/feature/ModelFeatureRenderer$CrumblingOverlay;)V",
        at = @At("TAIL"))
    private void fellesopt$dropHiddenSide(SignBlockEntity sign, SignRenderState state, float partialTicks, Vec3 camera,
                                          ModelFeatureRenderer.CrumblingOverlay breakProgress, CallbackInfo ci) {
        SignTextCulling.hiddenSide(sign, state, camera);
    }
}
