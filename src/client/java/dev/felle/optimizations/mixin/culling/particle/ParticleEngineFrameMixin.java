package dev.felle.optimizations.mixin.culling.particle;

import dev.felle.optimizations.culling.ParticleCulling;
import net.minecraft.client.Camera;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.state.level.ParticlesRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Frame boundaries for particle culling. Only {@code extract} is touched; FellesVisuals hooks {@code createParticle}. */
@Mixin(ParticleEngine.class)
public abstract class ParticleEngineFrameMixin {
    @Inject(method = "extract", at = @At("HEAD"))
    private void fellesopt$beginParticles(ParticlesRenderState state, Frustum frustum, Camera camera, float partialTickTime, CallbackInfo ci) {
        ParticleCulling.beginFrame(camera);
    }

    @Inject(method = "extract", at = @At("TAIL"))
    private void fellesopt$endParticles(ParticlesRenderState state, Frustum frustum, Camera camera, float partialTickTime, CallbackInfo ci) {
        ParticleCulling.endFrame();
    }
}
