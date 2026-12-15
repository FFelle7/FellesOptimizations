package dev.felle.optimizations.mixin.server.worldgentrace;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.felle.optimizations.diag.WorldgenTrace;
import net.minecraft.world.level.levelgen.densityfunction.DensityBuffer;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.synth.PerlinNoise;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(PerlinNoise.class)
public abstract class WorldgenPerlinTraceMixin {
    @WrapMethod(method = "addToVolume")
    private void fellesopt$tracePerlinVolume(DensityBuffer buffer, DensityVolume volume,
                                             double xzScale, double yScale, float amplitude,
                                             Operation<Void> original) {
        long t0 = System.nanoTime();
        try {
            original.call(buffer, volume, xzScale, yScale, amplitude);
        } finally {
            WorldgenTrace.recordPerlinVolume(volume.size(), System.nanoTime() - t0);
        }
    }
}
