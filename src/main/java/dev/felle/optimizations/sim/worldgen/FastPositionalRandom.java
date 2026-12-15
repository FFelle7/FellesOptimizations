package dev.felle.optimizations.sim.worldgen;

/**
 * Allocation-free single-sample positional random interface implemented on
 * {@code XoroshiroRandomSource$XoroshiroPositionalRandomFactory} (WG-15).
 */
public interface FastPositionalRandom {
    /** Bit-exact equivalent of {@code factory.at(x, y, z).nextFloat()} with zero object allocation. */
    float fellesopt$nextFloatAt(int x, int y, int z);
}
