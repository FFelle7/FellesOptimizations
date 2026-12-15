package dev.felle.optimizations.sim.worldgen;

/**
 * Direct zero-reflection accessor for {@code PalettedContainer.data} implemented by {@code FastPaletteCountMixin}.
 * Eliminates the {@code MethodHandle.invoke} overhead in {@code FastPaletteCount.readData} (3.79% of server CPU
 * in 100-bot JFR).
 */
public interface FastPaletteContainer {
    Object fellesopt$getData();
}
