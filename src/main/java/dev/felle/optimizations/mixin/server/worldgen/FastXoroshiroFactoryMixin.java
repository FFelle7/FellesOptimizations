package dev.felle.optimizations.mixin.server.worldgen;

import dev.felle.optimizations.sim.worldgen.FastPositionalRandom;
import net.minecraft.util.Mth;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/**
 * WG-15: Allocation-free single-sample {@code nextFloatAt(x, y, z)} on
 * {@code XoroshiroRandomSource$XoroshiroPositionalRandomFactory}.
 *
 * <p>Produces the exact IEEE-754 float returned by {@code at(x, y, z).nextFloat()} without allocating
 * {@code XoroshiroRandomSource}, {@code Xoroshiro128PlusPlus}, or {@code MarsagliaPolarGaussian}.
 */
@Mixin(targets = "net.minecraft.world.level.levelgen.XoroshiroRandomSource$XoroshiroPositionalRandomFactory")
public abstract class FastXoroshiroFactoryMixin implements FastPositionalRandom {
    @Shadow @Final private long seedLo;
    @Shadow @Final private long seedHi;

    @Override
    public float fellesopt$nextFloatAt(int x, int y, int z) {
        long lo = Mth.getSeed(x, y, z) ^ this.seedLo;
        long hi = this.seedHi;
        if ((lo | hi) == 0L) {
            lo = -7046029254386353131L;
            hi = 7640891576956012809L;
        }
        long nextLong = Long.rotateLeft(lo + hi, 17) + lo;
        return (float) (nextLong >>> 40) * 5.9604645E-8F;
    }
}
