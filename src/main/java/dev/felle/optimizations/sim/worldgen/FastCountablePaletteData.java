package dev.felle.optimizations.sim.worldgen;

import net.minecraft.world.level.chunk.PalettedContainer;

public interface FastCountablePaletteData<T> {
    boolean fellesopt$tryFastCount(PalettedContainer.CountConsumer<T> consumer);

    boolean fellesopt$tryReplaceSingleValue(T value);

    T fellesopt$getSingleValue();
}
