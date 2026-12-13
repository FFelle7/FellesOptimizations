package dev.felle.optimizations.mixin.render.particlesettings;

import dev.felle.optimizations.render.ParticleSettings;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ParticleEngine.class)
abstract class ParticleSettingsMixin {
    @Inject(method = "createTrackingEmitter(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/core/particles/ParticleOptions;)V",
        at = @At("HEAD"), cancellable = true)
    private void fellesopt$emitter(Entity entity, ParticleOptions options, CallbackInfo ci) {
        if (ParticleSettings.blockType(options)) ci.cancel();
    }

    @Inject(method = "createTrackingEmitter(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/core/particles/ParticleOptions;I)V",
        at = @At("HEAD"), cancellable = true)
    private void fellesopt$timedEmitter(Entity entity, ParticleOptions options, int lifeTime, CallbackInfo ci) {
        if (ParticleSettings.blockType(options)) ci.cancel();
    }

    // Verified 26.3 private provider lookup. Leaves FellesVisuals' createParticle hook intact.
    @Inject(method = "makeParticle", at = @At("HEAD"), cancellable = true)
    private void fellesopt$type(ParticleOptions options, double x, double y, double z, double xa, double ya, double za,
                               CallbackInfoReturnable<Particle> cir) {
        if (ParticleSettings.blockType(options)) cir.setReturnValue(null);
    }

    @Inject(method = "add", at = @At("HEAD"), cancellable = true)
    private void fellesopt$direct(Particle particle, CallbackInfo ci) {
        if (ParticleSettings.blockDirect(particle)) ci.cancel();
    }
}
