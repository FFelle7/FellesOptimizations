package dev.felle.optimizations.diag;

import dev.felle.optimizations.core.Setting;
import java.util.Locale;

/** Deterministic hardware heuristic, not a claim of benchmark-proven optimal settings. */
public final class OptimizationPolicy {
    public static final long GIB = 1024L * 1024 * 1024;
    public record Hardware(int threads, long heapBytes, long memoryBytes, boolean integratedGpu, boolean softwareGpu) {}
    public record Profile(String name, int renderDistance, int simulationDistance, double entityDistance, int entityBudget,
                          int detailDistance, int hiddenInterval, int locatorIcons, int pregenParallel) {
        public int value(Setting setting) {
            if (setting == Setting.ENTITY_BUDGET) return entityBudget;
            if (setting == Setting.SIGN_TEXT_DISTANCE || setting == Setting.NAME_TAG_MAX_DISTANCE) return detailDistance;
            if (setting == Setting.ITEM_LOD_DISTANCE) return 8;
            if (setting == Setting.HIDDEN_TICK_INTERVAL) return hiddenInterval;
            if (setting == Setting.HIDDEN_TICK_DISTANCE) return 8;
            if (setting == Setting.HIDDEN_TICK_PLAYERS) return 1;
            if (setting == Setting.GOVERNOR_MIN_DISTANCE) return 5;
            if (setting == Setting.PREGEN_PARALLEL) return pregenParallel;
            if (setting == Setting.DISTANT_DETAIL_DISTANCE) return detailDistance;
            if (setting == Setting.LOCATOR_BAR_MAX_ICONS) return locatorIcons;
            throw new IllegalArgumentException("No optimization policy for " + setting.key);
        }
    }

    private OptimizationPolicy() {}

    /** OpenGL may report OTHER even for a known discrete adapter. Unknown names keep the conservative fallback. */
    public static boolean dedicatedGpuName(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        return n.contains("geforce") || n.contains("quadro") || n.contains("rtx ") || n.contains("gtx ")
            || n.contains("radeon rx ") || n.contains("radeon pro ") || n.contains("arc a") || n.contains("arc b");
    }

    public static boolean softwareGpuName(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        return n.contains("llvmpipe") || n.contains("softpipe") || n.contains("swiftshader") || n.contains("software rasterizer")
            || n.contains("microsoft basic render");
    }

    public static Profile choose(Hardware h) {
        int threads = Math.max(1, h.threads());
        int parallel = Math.max(1, Math.min(8, threads / 2));
        if (h.softwareGpu() || threads <= 4 || h.heapBytes() <= 2 * GIB
            || (h.memoryBytes() > 0 && h.memoryBytes() <= 8 * GIB))
            return new Profile("Low-resource performance", 6, 5, 0.5, 64, 16, 8, 16, Math.min(2, parallel));
        if (h.integratedGpu() || threads <= 8 || h.heapBytes() <= 4 * GIB)
            return new Profile("Balanced performance", 8, 5, 0.75, 128, 24, 4, 24, Math.min(4, parallel));
        return new Profile("High-capacity performance", 12, 6, 1.0, 192, 32, 4, 32, parallel);
    }
}
