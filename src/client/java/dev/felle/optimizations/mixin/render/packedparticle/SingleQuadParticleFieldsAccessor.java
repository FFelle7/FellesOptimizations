package dev.felle.optimizations.mixin.render.packedparticle;

import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(SingleQuadParticle.class)
public interface SingleQuadParticleFieldsAccessor {
    @Accessor("quadSize") float fellesopt$quadSize();
    @Accessor("rCol") float fellesopt$rCol();
    @Accessor("gCol") float fellesopt$gCol();
    @Accessor("bCol") float fellesopt$bCol();
    @Accessor("alpha") float fellesopt$alpha();
    @Accessor("roll") float fellesopt$roll();
    @Accessor("oRoll") float fellesopt$oRoll();
    @Accessor("sprite") TextureAtlasSprite fellesopt$sprite();
}
