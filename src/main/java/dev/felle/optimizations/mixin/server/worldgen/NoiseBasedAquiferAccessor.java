package dev.felle.optimizations.mixin.server.worldgen;

import net.minecraft.world.level.levelgen.Aquifer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(Aquifer.NoiseBasedAquifer.class)
public interface NoiseBasedAquiferAccessor {
    @Accessor("skipSamplingAboveY")
    int fellesopt$skipSamplingAboveY();

    @Accessor("globalFluidPicker")
    Aquifer.FluidPicker fellesopt$globalFluidPicker();
}
