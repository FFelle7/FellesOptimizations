package dev.felle.optimizations.diag;

import dev.felle.optimizations.api.FellesOptApi;
import dev.felle.optimizations.core.Boot;
import dev.felle.optimizations.core.Feature;
import dev.felle.optimizations.core.Features;
import dev.felle.optimizations.culling.EntityCulling;
import dev.felle.optimizations.culling.BlockEntityCulling;
import dev.felle.optimizations.visibility.Visibility;
import dev.felle.optimizations.visibility.VisibilityService;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Text for {@code /fellesopt stats} and the feature summary log line. */
public final class StatsReport {
    private StatsReport() {}

    public static List<String> lines() {
        List<String> out = new ArrayList<>();
        out.add("FellesOptimizations" + (Boot.safeMode() ? " (SAFE MODE)" : ""));
        for (Feature f : Features.ALL) {
            out.add(String.format(Locale.ROOT, "%s [%s]: %s", f.id, f.tier, f.status()));
        }
        out.add(String.format(Locale.ROOT, "entity_culling: last frame %d tested, %d culled, %d name tag only, %d kept by rule",
            EntityCulling.lastFrameTested(), EntityCulling.lastFrameCulled(), EntityCulling.lastFrameNameTagOnly(), EntityCulling.lastFrameKeptByRule()));
        out.add(String.format(Locale.ROOT, "entity_culling: total %d tested, %d culled (%.1f%%), %d name tag only",
            EntityCulling.TOTAL_TESTED.get(), EntityCulling.TOTAL_CULLED.get(),
            percent(EntityCulling.TOTAL_CULLED.get(), EntityCulling.TOTAL_TESTED.get()), EntityCulling.TOTAL_NAME_TAG_ONLY.get()));
        out.add(String.format(Locale.ROOT, "block_entity_culling: last frame %d tested, %d culled, %d kept by rule; total %d / %d culled",
            BlockEntityCulling.lastFrameTested(), BlockEntityCulling.lastFrameCulled(), BlockEntityCulling.lastFrameKeptByRule(),
            BlockEntityCulling.TOTAL_CULLED.get(), BlockEntityCulling.TOTAL_TESTED.get()));
        VisibilityService v = Visibility.service();
        out.add(String.format(Locale.ROOT, "visibility: worker %s, %d targets, %d sections, last pass %d boxes in %.2f ms, %d passes",
            v.running() ? "running" : "stopped", v.targetCount(), v.sectionCount(), v.lastPassTargets(), v.lastPassMicros() / 1000.0, v.passes.get()));
        StutterDetector d = StutterMonitor.DETECTOR;
        out.add(String.format(Locale.ROOT, "frames: median %.2f ms, %d spikes (%d GC, %d other), %d GC pauses (%.0f ms total)",
            d.medianMs(), d.spikes(), d.gcSpikes(), d.otherSpikes(), StutterMonitor.GC_PAUSES.get(), StutterMonitor.GC_PAUSE_MICROS.get() / 1000.0));
        if (FellesOptApi.cullExemptionCount() > 0 || FellesOptApi.throttleInhibitorCount() > 0) {
            out.add("api: " + FellesOptApi.cullExemptionCount() + " cull exemption(s), " + FellesOptApi.throttleInhibitorCount() + " throttle inhibitor(s)");
        }
        return out;
    }

    public static List<String> stutterLines() {
        List<String> out = new ArrayList<>();
        StutterDetector d = StutterMonitor.DETECTOR;
        out.add(String.format(Locale.ROOT, "%d spikes: %d GC, %d other. Median frame %.2f ms.", d.spikes(), d.gcSpikes(), d.otherSpikes(), d.medianMs()));
        for (StutterDetector.Spike s : d.recent()) {
            out.add(String.format(Locale.ROOT, "  %.1f ms frame (median %.1f): %s%s", s.frameMs(), s.medianMs(), s.cause(),
                s.gcMs() > 0 ? String.format(Locale.ROOT, " (%.1f ms GC)", s.gcMs()) : ""));
        }
        return out;
    }

    /** One line for the log: every feature and its state. */
    public static String summaryLine() {
        StringBuilder sb = new StringBuilder("FellesOptimizations features:");
        int failed = 0, conflicted = 0, on = 0;
        for (Feature f : Features.ALL) {
            sb.append(' ').append(f.id).append('=').append(f.active() ? "on" : f.status());
            sb.append(';');
            if (f.active()) on++;
            if (f.failure() != null || (f.gateOpen() && !f.allMixinsApplied())) failed++;
            if (f.conflictMod() != null) conflicted++;
        }
        sb.append(String.format(Locale.ROOT, " | %d on, %d disabled by failure, %d standing down for other mods, safe mode %s",
            on, failed, conflicted, Boot.safeMode() ? "ON" : "off"));
        return sb.toString();
    }

    private static double percent(long part, long whole) { return whole == 0 ? 0 : part * 100.0 / whole; }
}
