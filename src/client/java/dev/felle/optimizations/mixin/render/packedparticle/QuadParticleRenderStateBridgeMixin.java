package dev.felle.optimizations.mixin.render.packedparticle;

import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.felle.optimizations.render.particle.DirectPackedParticleBridge;
import java.util.Set;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.QuadParticleRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Ensures {@link QuadParticleRenderState} submits groups that contain only zero-copy bridged packed particles, and
 * automatically drains them into vanilla storage if vanilla {@code layers()}/{@code buildLayer()} is invoked.
 */
@Mixin(QuadParticleRenderState.class)
public abstract class QuadParticleRenderStateBridgeMixin {
    @Shadow private int particleCount;

    @Inject(method = "submit", at = @At("HEAD"), cancellable = true)
    private void fellesopt$submitDirectPacked(SubmitNodeCollector collector, CameraRenderState camera, CallbackInfo ci) {
        QuadParticleRenderState self = (QuadParticleRenderState) (Object) this;
        if (this.particleCount <= 0 && DirectPackedParticleBridge.hasPending(self)) {
            collector.submitQuadParticleGroup(self);
            ci.cancel();
        }
    }

    @Inject(method = "layers", at = @At("HEAD"))
    private void fellesopt$drainBeforeLayers(CallbackInfoReturnable<Set<SingleQuadParticle.Layer>> cir) {
        QuadParticleRenderState self = (QuadParticleRenderState) (Object) this;
        DirectPackedParticleBridge.drainIfPending(self, true, true);
    }

    @Inject(method = "buildLayer", at = @At("HEAD"))
    private void fellesopt$drainBeforeBuildLayer(SingleQuadParticle.Layer layer, VertexConsumer consumer, CallbackInfo ci) {
        QuadParticleRenderState self = (QuadParticleRenderState) (Object) this;
        DirectPackedParticleBridge.drainIfPending(self, !layer.translucent(), layer.translucent());
    }
}
