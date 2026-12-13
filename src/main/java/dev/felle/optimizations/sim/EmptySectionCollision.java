package dev.felle.optimizations.sim;

import dev.felle.optimizations.core.ExperimentalFlags;
import java.util.Locale;
import net.fabricmc.loader.api.FabricLoader;

/**
 * Counters and status for opt-in lazy single-section canonical-air server collision skipping (S4/E1).
 *
 * <p>Activated by {@code -Dfellesopt.emptySectionCollision=true} (stands down under Lithium or safe mode).
 */
public final class EmptySectionCollision {
    public static final String PROPERTY = "fellesopt.emptySectionCollision";

    private static volatile boolean runtimeEnabled = true;
    private static long checked;
    private static long shortCircuited;
    private static long skippedNonAir;
    private static long skippedBoundsOrContext;

    private EmptySectionCollision() {}

    public static boolean enabledByFlag() {
        return ExperimentalFlags.emptySectionCollision() && !FabricLoader.getInstance().isModLoaded("lithium");
    }

    public static boolean runtimeEnabled() { return runtimeEnabled; }
    public static void setRuntimeEnabled(boolean enabled) { runtimeEnabled = enabled; }

    public static void recordShortCircuit() {
        checked++;
        shortCircuited++;
    }

    public static void recordNonAir() {
        checked++;
        skippedNonAir++;
    }

    public static void recordIneligible() {
        checked++;
        skippedBoundsOrContext++;
    }

    public static long checked() { return checked; }
    public static long shortCircuited() { return shortCircuited; }

    public static void resetCounters() {
        checked = shortCircuited = skippedNonAir = skippedBoundsOrContext = 0L;
    }

    public static String summary() {
        double pct = checked > 0 ? (100.0 * shortCircuited / checked) : 0.0;
        return String.format(Locale.ROOT,
            "EmptySectionCollision: checked=%d short_circuited=%d (%.1f%%) non_air=%d ineligible=%d",
            checked, shortCircuited, pct, skippedNonAir, skippedBoundsOrContext);
    }
}
