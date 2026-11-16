package dev.felle.optimizations.mixin.sim.push;

import dev.felle.optimizations.sim.ClientPushSkip;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Skips the client-side push scan when it cannot find anything (see {@link ClientPushSkip}). */
@Mixin(LivingEntity.class)
public abstract class LivingEntityPushMixin {
    @Inject(method = "pushEntities", at = @At("HEAD"), cancellable = true)
    private void fellesopt$skipEmptyPushScan(CallbackInfo ci) {
        if (ClientPushSkip.skip((LivingEntity) (Object) this)) ci.cancel();
    }
}
