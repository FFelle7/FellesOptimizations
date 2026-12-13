package dev.felle.optimizations.mixin.culling.particle;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.felle.optimizations.culling.ParticleCulling;
import net.minecraft.client.particle.QuadParticleGroup;
import net.minecraft.client.renderer.culling.Frustum;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Adds the occlusion answer to vanilla's per-particle frustum test. */
@Mixin(QuadParticleGroup.class)
public abstract class QuadParticleGroupMixin {
    @WrapOperation(method = "extractRenderState", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/renderer/culling/Frustum;pointInFrustum(DDD)Z"))
    private boolean fellesopt$occlusion(Frustum frustum, double x, double y, double z, Operation<Boolean> original) {
        return original.call(frustum, x, y, z) && !ParticleCulling.hidden(x, y, z);
    }
}
