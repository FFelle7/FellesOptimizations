package dev.felle.optimizations.mixin.render.particlelight;

import dev.felle.optimizations.render.ParticleLightCache;
import dev.felle.optimizations.sim.ClientTicks;
import net.minecraft.client.particle.Particle;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Reuses a particle's light value while it stays in the same block during the same client tick. Subclasses that
 * override {@code getLightCoords} and call {@code super} get the cached base value, as before.
 */
@Mixin(Particle.class)
public abstract class ParticleLightMixin {
    @Shadow protected double x;
    @Shadow protected double y;
    @Shadow protected double z;

    @Unique private long fellesopt$lightPos = Long.MIN_VALUE;
    @Unique private int fellesopt$lightTick = Integer.MIN_VALUE;
    @Unique private int fellesopt$light;

    @Inject(method = "getLightCoords", at = @At("HEAD"), cancellable = true)
    private void fellesopt$cachedLight(float a, CallbackInfoReturnable<Integer> cir) {
        if (!ParticleLightCache.active()) return;
        if (fellesopt$lightTick == ClientTicks.now() && fellesopt$lightPos == BlockPos.asLong(Mth.floor(x), Mth.floor(y), Mth.floor(z))) {
            ParticleLightCache.hits++;
            cir.setReturnValue(fellesopt$light);
        }
    }

    @Inject(method = "getLightCoords", at = @At("RETURN"))
    private void fellesopt$storeLight(float a, CallbackInfoReturnable<Integer> cir) {
        if (!ParticleLightCache.active()) return;
        ParticleLightCache.misses++;
        fellesopt$lightPos = BlockPos.asLong(Mth.floor(x), Mth.floor(y), Mth.floor(z));
        fellesopt$lightTick = ClientTicks.now();
        fellesopt$light = cir.getReturnValueI();
    }
}
