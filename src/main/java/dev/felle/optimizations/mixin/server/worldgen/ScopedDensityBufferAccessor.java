package dev.felle.optimizations.mixin.server.worldgen;

import net.minecraft.world.level.levelgen.densityfunction.ScopedDensityBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(ScopedDensityBuffer.class)
public interface ScopedDensityBufferAccessor {
    @Invoker("restore")
    void fellesopt$restore(int size);
}
