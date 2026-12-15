package dev.felle.optimizations.mixin.render.packedparticle;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.felle.optimizations.render.particle.PackedTownParticles;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.particles.ParticleOptions;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Wraps void {@code ClientLevel.doAddParticle} calls in a try/finally non-escaping scope so eligible exact
 * {@code SuspendedTownParticle} instances can be packed into {@link PackedTownParticles} when drained into
 * {@code QuadParticleGroup}, while preserving exception safety and keeping direct {@code createParticle} callers intact.
 */
@Mixin(ClientLevel.class)
public abstract class ClientLevelNonEscapingParticleMixin {
    @WrapMethod(method = "doAddParticle")
    private void fellesopt$wrapDoAddParticle(ParticleOptions options, boolean overrideLimiter, boolean alwaysVisible,
                                             double x, double y, double z, double xd, double yd, double zd,
                                             Operation<Void> original) {
        PackedTownParticles.enterNonEscapingSpawn();
        try {
            original.call(options, overrideLimiter, alwaysVisible, x, y, z, xd, yd, zd);
        } finally {
            PackedTownParticles.exitNonEscapingSpawn();
        }
    }
}
