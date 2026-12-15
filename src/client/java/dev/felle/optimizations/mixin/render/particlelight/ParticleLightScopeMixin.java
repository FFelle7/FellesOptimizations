package dev.felle.optimizations.mixin.render.particlelight;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.felle.optimizations.render.ParticleLightCache;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.state.level.ParticlesRenderState;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(ParticleEngine.class)
public abstract class ParticleLightScopeMixin {
    @WrapMethod(method = "extract")
    private void fellesopt$beginLightScope(ParticlesRenderState state, Frustum frustum, Camera camera,
                                           float partialTick, Operation<Void> original) {
        boolean scoped = ParticleLightCache.begin(Minecraft.getInstance().level);
        try {
            original.call(state, frustum, camera, partialTick);
        } finally {
            if (scoped) ParticleLightCache.end();
        }
    }
}
