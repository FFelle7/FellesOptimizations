package dev.felle.optimizations.mixin.server.worldgen;

import net.minecraft.world.level.chunk.SingleValuePalette;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(SingleValuePalette.class)
public interface SingleValuePaletteAccessor<T> {
    @Accessor("value")
    void fellesopt$setValue(T value);
}
