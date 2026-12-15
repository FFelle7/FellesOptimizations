package dev.felle.optimizations.mixin.render.packedparticle;

import dev.felle.optimizations.render.particle.PackedTownParticles;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.Particle;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Tags particles constructed inside non-escaping {@code ClientLevel.doAddParticle} scopes. */
@Mixin(Particle.class)
public abstract class ParticlePackedTagMixin implements PackedTownParticles.NonEscapingTag {
    @Unique
    private boolean fellesopt$nonEscaping;

    @Inject(method = "<init>(Lnet/minecraft/client/multiplayer/ClientLevel;DDD)V", at = @At("RETURN"))
    private void fellesopt$tagInit4(ClientLevel level, double x, double y, double z, CallbackInfo ci) {
        if (PackedTownParticles.isNonEscapingSpawn()) {
            this.fellesopt$nonEscaping = true;
        }
    }

    @Override
    public boolean fellesopt$isNonEscaping() {
        return fellesopt$nonEscaping;
    }

    @Override
    public void fellesopt$setNonEscaping(boolean nonEscaping) {
        this.fellesopt$nonEscaping = nonEscaping;
    }
}
