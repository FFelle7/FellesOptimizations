package dev.felle.optimizations.mixin.server.sharedlight;

import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.lighting.LightEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(LevelLightEngine.class)
public interface LevelLightEngineLayersAccessor {
    @Accessor("blockEngine")
    LightEngine<?, ?> fellesopt$blockEngine();

    @Accessor("skyEngine")
    LightEngine<?, ?> fellesopt$skyEngine();
}
