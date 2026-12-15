package dev.felle.optimizations.mixin.server.worldgen;

import dev.felle.optimizations.sim.worldgen.FastCountablePaletteData;
import dev.felle.optimizations.sim.worldgen.FastPaletteCount;
import net.minecraft.util.BitStorage;
import net.minecraft.util.ZeroBitStorage;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.SingleValuePalette;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

@Mixin(targets = "net.minecraft.world.level.chunk.PalettedContainer$Data")
abstract class FastPaletteDataMixin<T> implements FastCountablePaletteData<T> {
    @Shadow @Final private BitStorage storage;
    @Shadow @Final private Palette<T> palette;

    @Override
    public boolean fellesopt$tryFastCount(PalettedContainer.CountConsumer<T> consumer) {
        return FastPaletteCount.tryCount(this.storage, this.palette, consumer);
    }

    @Override
    @SuppressWarnings("unchecked")
    public boolean fellesopt$tryReplaceSingleValue(T value) {
        if (this.storage instanceof ZeroBitStorage && this.palette instanceof SingleValuePalette<?> svp) {
            ((SingleValuePaletteAccessor<T>) svp).fellesopt$setValue(value);
            return true;
        }
        return false;
    }

    @Override
    public T fellesopt$getSingleValue() {
        if (this.storage instanceof ZeroBitStorage && this.palette instanceof SingleValuePalette<?>) {
            return this.palette.valueFor(0);
        }
        return null;
    }
}
