package dev.felle.optimizations.diag;

import dev.felle.optimizations.sim.worldgen.WorldgenOptimizations;
import java.util.Locale;
import java.util.concurrent.atomic.LongAdder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Opt-in worldgen stage and {@code PerlinNoise.addToVolume} attribution profiler ({@code -Dfellesopt.traceWorldgen=true}).
 *
 * <p>Measures exact worker CPU time across real Overworld {@code NoiseBasedChunkGenerator} stages ({@code doFill},
 * {@code buildSurface}, {@code generateCarvers}) and {@code PerlinNoise.addToVolume} calls/cells so GPU density
 * offload speedup can be bounded by the real end-to-end Amdahl fraction.
 */
public final class WorldgenTrace {
    public static final String PROPERTY = "fellesopt.traceWorldgen";
    private static final Logger LOG = LoggerFactory.getLogger("FellesOptWorldgenTrace");

    private static final LongAdder DO_FILL_CALLS = new LongAdder();
    private static final LongAdder DO_FILL_NANOS = new LongAdder();
    private static final LongAdder SURFACE_CALLS = new LongAdder();
    private static final LongAdder SURFACE_NANOS = new LongAdder();
    private static final LongAdder CARVER_CALLS = new LongAdder();
    private static final LongAdder CARVER_NANOS = new LongAdder();
    private static final LongAdder PERLIN_CALLS = new LongAdder();
    private static final LongAdder PERLIN_CELLS = new LongAdder();
    private static final LongAdder PERLIN_NANOS = new LongAdder();
    private static volatile long firstSampleNanos;
    private static volatile long lastSampleNanos;

    private WorldgenTrace() {}

    public static boolean enabled() {
        return Boolean.getBoolean(PROPERTY);
    }

    private static void markWall(long now) {
        if (firstSampleNanos == 0L) firstSampleNanos = now;
        lastSampleNanos = now;
    }

    public static void recordDoFill(long nanos) {
        DO_FILL_CALLS.increment();
        DO_FILL_NANOS.add(nanos);
        markWall(System.nanoTime());
    }

    public static void recordBuildSurface(long nanos) {
        SURFACE_CALLS.increment();
        SURFACE_NANOS.add(nanos);
        markWall(System.nanoTime());
    }

    public static void recordGenerateCarvers(long nanos) {
        CARVER_CALLS.increment();
        CARVER_NANOS.add(nanos);
        markWall(System.nanoTime());
    }

    public static void recordPerlinVolume(int cells, long nanos) {
        PERLIN_CALLS.increment();
        PERLIN_CELLS.add(cells);
        PERLIN_NANOS.add(nanos);
    }

    public static void logAndReset() {
        if (!enabled()) return;
        long dfC = DO_FILL_CALLS.sumThenReset();
        long dfN = DO_FILL_NANOS.sumThenReset();
        long sfC = SURFACE_CALLS.sumThenReset();
        long sfN = SURFACE_NANOS.sumThenReset();
        long cvC = CARVER_CALLS.sumThenReset();
        long cvN = CARVER_NANOS.sumThenReset();
        long plC = PERLIN_CALLS.sumThenReset();
        long plCells = PERLIN_CELLS.sumThenReset();
        long plN = PERLIN_NANOS.sumThenReset();
        long wallN = Math.max(0L, lastSampleNanos - firstSampleNanos);
        firstSampleNanos = 0L;
        lastSampleNanos = 0L;
        if (dfC == 0 && plC == 0) return;

        long terrainN = dfN + sfN + cvN;
        double perlinPctDoFill = dfN > 0 ? (plN * 100.0) / dfN : 0.0;
        double perlinPctTerrain = terrainN > 0 ? (plN * 100.0) / terrainN : 0.0;
        LOG.info(String.format(Locale.ROOT,
            "WorldgenTrace: doFill=%d (%.2fms, %.3fms/chunk) buildSurface=%d (%.2fms, %.3fms/chunk) "
                + "generateCarvers=%d (%.2fms, %.3fms/chunk) terrainTotal=%.2fms (%.3fms/chunk) | "
                + "PerlinNoise.addToVolume=%d calls, %d cells (%.1f cells/call), %.2fms (%.3fms/chunk) "
                + "[%.1f%% of doFill, %.1f%% of buildTerrain] | span_wall=%.2fms",
            dfC, dfN / 1e6, dfC > 0 ? (dfN / 1e6) / dfC : 0.0,
            sfC, sfN / 1e6, sfC > 0 ? (sfN / 1e6) / sfC : 0.0,
            cvC, cvN / 1e6, cvC > 0 ? (cvN / 1e6) / cvC : 0.0,
            terrainN / 1e6, dfC > 0 ? (terrainN / 1e6) / dfC : 0.0,
            plC, plCells, plC > 0 ? (double) plCells / plC : 0.0,
            plN / 1e6, dfC > 0 ? (plN / 1e6) / dfC : 0.0,
            perlinPctDoFill, perlinPctTerrain, wallN / 1e6));
        if (WorldgenOptimizations.fastPaletteCountEnabled()
            || WorldgenOptimizations.fastMaterialRulesEnabled()
            || WorldgenOptimizations.fastDoFillEnabled()) {
            LOG.info(WorldgenOptimizations.summary());
        }
    }
}
