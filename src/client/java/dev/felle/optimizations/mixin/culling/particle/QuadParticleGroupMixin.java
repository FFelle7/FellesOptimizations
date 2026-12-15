package dev.felle.optimizations.mixin.culling.particle;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import dev.felle.optimizations.culling.ParticleCulling;
import net.minecraft.client.particle.QuadParticleGroup;
import net.minecraft.client.particle.SingleQuadParticle;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Preserve the composed frustum result. Operation.call would box three doubles for every particle. */
@Mixin(QuadParticleGroup.class)
public abstract class QuadParticleGroupMixin {
    @ModifyExpressionValue(method = "extractRenderState", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/renderer/culling/Frustum;pointInFrustum(DDD)Z"), require = 1)
    private boolean fellesopt$occlusion(boolean visible, @Local SingleQuadParticle particle) {
        if (!visible || !ParticleCulling.inFrame()) return visible;
        ParticlePositionAccessor pos = (ParticlePositionAccessor) particle;
        return !ParticleCulling.hidden(pos.fellesopt$occlusionX(), pos.fellesopt$occlusionY(), pos.fellesopt$occlusionZ());
    }
}
