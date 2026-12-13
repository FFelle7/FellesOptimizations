package dev.felle.optimizations.mixin.render.packedparticle;

import net.minecraft.client.particle.ExplodeParticle;
import net.minecraft.client.particle.SpriteSet;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(ExplodeParticle.class)
public interface ExplodeParticleFieldsAccessor {
    @Accessor("sprites") SpriteSet fellesopt$sprites();
}
