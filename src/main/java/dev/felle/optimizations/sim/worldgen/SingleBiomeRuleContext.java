package dev.felle.optimizations.sim.worldgen;

import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;

/**
 * Internal hook implemented by {@code MaterialRuleContext} (WG-20B) exposing a pre-extracted single biome
 * whenever {@code possibleBiomes.size() == 1}.
 */
public interface SingleBiomeRuleContext {
    Holder<Biome> fellesopt$singleBiome();
}
