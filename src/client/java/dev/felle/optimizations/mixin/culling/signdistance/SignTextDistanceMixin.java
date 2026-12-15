package dev.felle.optimizations.mixin.culling.signdistance;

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

/** Drops distant sign text (VISUAL tier, off by default). */
@Mixin(AbstractSignRenderer.class)
public abstract class SignTextDistanceMixin {
    @Inject(method = "extractRenderState(Lnet/minecraft/world/level/block/entity/SignBlockEntity;Lnet/minecraft/client/renderer/blockentity/state/SignRenderState;FLnet/minecraft/world/phys/Vec3;Lnet/minecraft/client/renderer/feature/ModelFeatureRenderer$CrumblingOverlay;)V",
        at = @At("TAIL"))
    private void fellesopt$dropDistantText(SignBlockEntity sign, SignRenderState state, float partialTicks, Vec3 camera,
                                           ModelFeatureRenderer.CrumblingOverlay breakProgress, CallbackInfo ci) {
        SignTextCulling.distance(sign, state, camera);
    }
}
