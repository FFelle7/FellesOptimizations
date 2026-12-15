package dev.felle.optimizations.mixin.render.gpuparticle;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(targets = "net.minecraft.client.renderer.state.level.QuadParticleRenderState$Storage")
public interface QuadParticleStorageAccessor {
    @Accessor("floatValues")
    float[] fellesopt$floatValues();

    @Accessor("intValues")
    int[] fellesopt$intValues();

    @Accessor("currentParticleIndex")
    int fellesopt$currentParticleIndex();
}
