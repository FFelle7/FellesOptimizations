package dev.felle.optimizations.mixin.culling.particle;

import net.minecraft.client.particle.Particle;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Independent of the optional packed-particle field layout. Only the exact coordinates used by the frustum. */
@Mixin(Particle.class)
public interface ParticlePositionAccessor {
    @Accessor("x") double fellesopt$occlusionX();
    @Accessor("y") double fellesopt$occlusionY();
    @Accessor("z") double fellesopt$occlusionZ();
}
