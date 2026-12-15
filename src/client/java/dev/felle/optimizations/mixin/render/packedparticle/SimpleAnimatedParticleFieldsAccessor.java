package dev.felle.optimizations.mixin.render.packedparticle;

import net.minecraft.client.particle.SimpleAnimatedParticle;
import net.minecraft.client.particle.SpriteSet;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(SimpleAnimatedParticle.class)
public interface SimpleAnimatedParticleFieldsAccessor {
    @Accessor("sprites") SpriteSet fellesopt$sprites();
    @Accessor("hasFade") boolean fellesopt$hasFade();
}
