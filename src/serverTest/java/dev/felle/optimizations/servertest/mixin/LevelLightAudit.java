package dev.felle.optimizations.servertest.mixin;

import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.lighting.LightEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(LevelLightEngine.class)
public interface LevelLightAudit {
    @Accessor("blockEngine") LightEngine<?,?> lab$block();
    @Accessor("skyEngine") LightEngine<?,?> lab$sky();
}
