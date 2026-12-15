package dev.felle.optimizations.mixin.render.modelcontext;

import dev.felle.optimizations.render.TextureOpacity;
import net.minecraft.client.model.geom.ModelPart;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/** One-entry opacity cache on each model cube (see {@link TextureOpacity#cubeFlags}). */
@Mixin(ModelPart.Cube.class)
public abstract class CubeOpacityCacheMixin implements TextureOpacity.CubeCache {
    @Unique private long fellesopt$token;
    @Unique private int fellesopt$flags;

    @Override public long fellesopt$opacityToken() { return fellesopt$token; }

    @Override public int fellesopt$opacityFlags() { return fellesopt$flags; }

    @Override
    public void fellesopt$setOpacity(long token, int flags) {
        fellesopt$token = token;
        fellesopt$flags = flags;
    }
}
