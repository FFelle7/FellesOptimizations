package dev.felle.optimizations.diag;

import dev.felle.optimizations.api.FellesOptApi;
import dev.felle.optimizations.core.Boot;
import dev.felle.optimizations.core.Feature;
import dev.felle.optimizations.core.Features;
import dev.felle.optimizations.core.Setting;
import dev.felle.optimizations.culling.EntityBudget;
import dev.felle.optimizations.culling.EntityCulling;
import dev.felle.optimizations.culling.BlockEntityCulling;
import dev.felle.optimizations.culling.HologramFastPath;
import dev.felle.optimizations.culling.ParticleCulling;
import dev.felle.optimizations.culling.SignTextCulling;
import dev.felle.optimizations.render.DroppedItemLod;
import dev.felle.optimizations.render.ParticleLightCache;
import dev.felle.optimizations.sim.ClientPushSkip;
import dev.felle.optimizations.sim.HiddenEntityTicks;
import dev.felle.optimizations.sim.Pregen;
import dev.felle.optimizations.sim.ServerGovernor;
import dev.felle.optimizations.sim.WorkerPriority;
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
        out.add(String.format(Locale.ROOT, "particle_culling: last frame %d tested, %d culled in %d blocks; total %d / %d culled",
            ParticleCulling.lastFrameTested(), ParticleCulling.lastFrameCulled(), ParticleCulling.lastFrameCells(),
            ParticleCulling.TOTAL_CULLED.get(), ParticleCulling.TOTAL_TESTED.get()));
        out.add(String.format(Locale.ROOT, "particle_light_cache: %d lookups reused, %d done (%.1f%% reused)",
            ParticleLightCache.hits, ParticleLightCache.misses, percent(ParticleLightCache.hits, ParticleLightCache.hits + ParticleLightCache.misses)));
        out.add(String.format(Locale.ROOT, "client_push_skip: %d crowding scans skipped, %d kept (%.1f%% skipped)",
            ClientPushSkip.SKIPPED.get(), ClientPushSkip.KEPT.get(), percent(ClientPushSkip.SKIPPED.get(), ClientPushSkip.SKIPPED.get() + ClientPushSkip.KEPT.get())));
        out.add(String.format(Locale.ROOT, "sign text: %d hidden sides skipped, %d distant signs skipped; holograms: %d name-tag-only draws",
            SignTextCulling.SIDES_SKIPPED.get(), SignTextCulling.DISTANT_SKIPPED.get(), HologramFastPath.APPLIED.get()));
        out.add(String.format(Locale.ROOT, "entity_budget: last frame %d of %d in view hidden (budget %d); dropped_item_lod: %d stacks reduced",
            EntityBudget.lastFrameCulled(), EntityBudget.lastFrameCandidates(), Setting.ENTITY_BUDGET.get(), DroppedItemLod.REDUCED.get()));
        out.add(String.format(Locale.ROOT, "hidden_entity_ticks: %d ticks skipped, %d run; worker_priority: %d workers lowered",
            HiddenEntityTicks.SKIPPED.get(), HiddenEntityTicks.RUN.get(), WorkerPriority.lastLoweredCount()));
        out.add(String.format(Locale.ROOT, "server_governor: %s, %d changes; %s",
            ServerGovernor.currentDistance() < 0 ? "not steering" : "simulation distance " + ServerGovernor.currentDistance(),
            ServerGovernor.changeCount(), Pregen.status()));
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
