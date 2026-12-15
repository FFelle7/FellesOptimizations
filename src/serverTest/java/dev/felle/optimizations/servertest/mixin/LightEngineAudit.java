package dev.felle.optimizations.servertest.mixin;

import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import net.minecraft.world.level.lighting.LightEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(LightEngine.class)
public interface LightEngineAudit {
    @Accessor("increaseQueue") LongArrayFIFOQueue lab$increase();
    @Accessor("decreaseQueue") LongArrayFIFOQueue lab$decrease();
}
