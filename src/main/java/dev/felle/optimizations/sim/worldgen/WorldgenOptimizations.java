package dev.felle.optimizations.sim.worldgen;

import dev.felle.optimizations.core.Boot;
import dev.felle.optimizations.core.ExperimentalFlags;
import java.util.Locale;
import java.util.concurrent.atomic.LongAdder;

/**
 * Opt-in lossless world-generation and chunk-storage optimizations (WG-1 / WG-2 / WG-3).
 *
 * <ul>
 *   <li>{@code -Dfellesopt.fastPaletteCount=true}: Direct-array {@code PalettedContainer.count()} for {@code bits <= 8}.
 *   <li>{@code -Dfellesopt.fastMaterialRules=true}: Constant-folding {@code MaterialRule} compiler + empty-chunk
 *       {@code OreVeinRule} pruning + pooled density buffer reuse.
 *   <li>{@code -Dfellesopt.fastDoFill=true}: Hoisted section/defaultBlock, top-down heightmap guard, and fast
 *       solid-density / sky-air bypass in {@code NoiseBasedChunkGenerator.doFill}.
 *   <li>{@code -Dfellesopt.fastWorldgen=true}: Enables all three.
 * </ul>
 */
public final class WorldgenOptimizations {
    public static final String ALL_PROP = "fellesopt.fastWorldgen";
    public static final String PALETTE_COUNT_PROP = "fellesopt.fastPaletteCount";
    public static final String MATERIAL_RULES_PROP = "fellesopt.fastMaterialRules";
    public static final String DO_FILL_PROP = "fellesopt.fastDoFill";

    public static final LongAdder REENCODES = new LongAdder();
    public static final LongAdder REENCODE_BYTES = new LongAdder();
    public static final LongAdder REENCODE_FALLBACK = new LongAdder();
    public static final boolean FOUR_BIT_REQUESTED = Boolean.getBoolean("fellesopt.fourBitWords");
    public static final LongAdder FOUR_BIT_SECTIONS = new LongAdder();
    public static final LongAdder FOUR_BIT_UNIFORM_WORDS = new LongAdder();
    public static final LongAdder FOUR_BIT_ALIAS = new LongAdder();
    public static final LongAdder FOUR_BIT_SPARSE = new LongAdder();
    public static final LongAdder FOUR_BIT_UNAVAILABLE = new LongAdder();
    public static final LongAdder PALETTE_COUNTS_FAST = new LongAdder();
    public static final LongAdder PALETTE_COUNTS_FALLBACK = new LongAdder();
    public static final LongAdder MATERIAL_COMPILES = new LongAdder();
    public static final LongAdder MATERIAL_RULES_PRUNED = new LongAdder();
    public static final LongAdder ORE_VEINS_SKIPPED = new LongAdder();
    public static final LongAdder ORE_VEINS_ACTIVE = new LongAdder();
    public static final LongAdder DO_FILL_CHUNKS = new LongAdder();
    public static final LongAdder DO_FILL_SOLID_BYPASS = new LongAdder();
    public static final LongAdder DO_FILL_SKY_AIR_BYPASS = new LongAdder();

    private static volatile boolean runtimeEnabled = true;
    private static final java.util.concurrent.atomic.AtomicInteger DENSITY_POOL_EPOCH = new java.util.concurrent.atomic.AtomicInteger();

    private WorldgenOptimizations() {}

    public static int densityPoolEpoch() {
        return DENSITY_POOL_EPOCH.get();
    }

    public static void bumpDensityPoolEpoch() {
        DENSITY_POOL_EPOCH.incrementAndGet();
    }

    public static boolean isRuntimeEnabled() {
        return runtimeEnabled;
    }

    public static void setRuntimeEnabled(boolean enabled) {
        runtimeEnabled = enabled;
    }

    public static boolean fastPaletteCountEnabled() {
        return !Boot.safeMode() && (ExperimentalFlags.fastWorldgen() || Boolean.getBoolean(PALETTE_COUNT_PROP));
    }

    public static boolean fastMaterialRulesEnabled() {
        return !Boot.safeMode() && (ExperimentalFlags.fastWorldgen() || Boolean.getBoolean(MATERIAL_RULES_PROP));
    }

    public static boolean fastDoFillEnabled() {
        return !Boot.safeMode() && (ExperimentalFlags.fastWorldgen() || Boolean.getBoolean(DO_FILL_PROP));
    }

    public static String summary() {
        return String.format(Locale.ROOT,
            "WorldgenOpt: paletteCount(fast=%d fallback=%d) materialRules(compiles=%d pruned=%d oreSkip=%d oreActive=%d) "
                + "doFill(chunks=%d solidBypass=%d skyAirBypass=%d)",
            PALETTE_COUNTS_FAST.sum(), PALETTE_COUNTS_FALLBACK.sum(),
            MATERIAL_COMPILES.sum(), MATERIAL_RULES_PRUNED.sum(),
            ORE_VEINS_SKIPPED.sum(), ORE_VEINS_ACTIVE.sum(),
            DO_FILL_CHUNKS.sum(), DO_FILL_SOLID_BYPASS.sum(), DO_FILL_SKY_AIR_BYPASS.sum())
            + " reencode=" + REENCODES.sum() + " scratchPayloadBytes=" + REENCODE_BYTES.sum()
            + " reencodeFallback=" + REENCODE_FALLBACK.sum()
            + " fourBitWords(requested=" + FOUR_BIT_REQUESTED + " sections=" + FOUR_BIT_SECTIONS.sum()
            + " uniformWords=" + FOUR_BIT_UNIFORM_WORDS.sum() + " alias=" + FOUR_BIT_ALIAS.sum()
            + " sparse=" + FOUR_BIT_SPARSE.sum() + " unavailable=" + FOUR_BIT_UNAVAILABLE.sum() + ")";
    }
}
