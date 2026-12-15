package dev.felle.optimizations.diag;

import dev.felle.optimizations.api.FellesOptApi;
import dev.felle.optimizations.core.Boot;
import dev.felle.optimizations.core.CompatCapabilities;
import dev.felle.optimizations.core.Feature;
import dev.felle.optimizations.core.Features;
import dev.felle.optimizations.core.Setting;
import dev.felle.optimizations.culling.EntityBudget;
import dev.felle.optimizations.culling.EntityCulling;
import dev.felle.optimizations.culling.BlockEntityCulling;
import dev.felle.optimizations.culling.HologramFastPath;
import dev.felle.optimizations.culling.ParticleCulling;
import dev.felle.optimizations.culling.SignTextCulling;
import dev.felle.optimizations.hud.LocatorBarOptimizer;
import dev.felle.optimizations.render.CubeCulling;
import dev.felle.optimizations.render.DistantAnimation;
import dev.felle.optimizations.render.DroppedItemLod;
import dev.felle.optimizations.render.ItemFaces;
import dev.felle.optimizations.render.TextureOpacity;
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
        out.addAll(experimentalLines());
        var sodium = CompatCapabilities.sodiumCuboid();
        out.add("Sodium " + sodium.version() + " cuboid path. " + sodium.reason());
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
        out.add("particle_settings: " + dev.felle.optimizations.render.ParticleSettings.BLOCKED.get() + " particles prevented from spawning");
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
            ServerGovernor.changeCount(), Pregen.status(net.minecraft.client.Minecraft.getInstance().getSingleplayerServer())));
        out.add(String.format(Locale.ROOT, "model cubes: %d empty skipped, %d culled (%d faces); item quads: %d back faces culled, %d distant edges dropped; textures read %d, unknown %d",
            CubeCulling.cubesSkipped, CubeCulling.cubesCulled, CubeCulling.facesCulled, ItemFaces.quadsCulled, ItemFaces.quadsSimplified,
            TextureOpacity.texturesRead, TextureOpacity.texturesUnknown));
        out.add("Texture opacity cache: " + TextureOpacity.cacheSummary());
        out.add(String.format(Locale.ROOT, "distant animation: %d states reused, %d extracted, %d retained, %d evicted", DistantAnimation.reused, DistantAnimation.extracted, DistantAnimation.entries(), DistantAnimation.evictions()));
        out.addAll(LocatorBarOptimizer.lines());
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

    /** Live admission counters for the opt-in experimental beta features (cumulative since launch). */
    public static List<String> experimentalLines() {
        List<String> out = new ArrayList<>();
        out.add("experimental beta: " + dev.felle.optimizations.core.ExperimentalFlags.summary());
        if (!dev.felle.optimizations.core.ExperimentalFlags.anyEnabled()) return out;
        out.add(String.format(Locale.ROOT, "  dispatcher scope: %d main-world prepares, %d auxiliary prepares left vanilla (other mods)",
            dev.felle.optimizations.render.gpu.GpuDispatcherScope.mainPrepares(), dev.felle.optimizations.render.gpu.GpuDispatcherScope.auxiliaryPrepares()));
        if (dev.felle.optimizations.core.ExperimentalFlags.gpuInstancedItems()) {
            var r = dev.felle.optimizations.render.gpu.GpuInstancedItemRenderer.instance();
            out.add(String.format(Locale.ROOT, "  gpu_instanced_items: %d submits on GPU, %d quads eliminated, %d instanced draws%s",
                r.submitsAdmitted(), r.quadsEliminated(), r.instancedDrawCalls(), r.disabledByError() ? " (DISABLED BY ERROR)" : ""));
        }
        if (dev.felle.optimizations.core.ExperimentalFlags.gpuInstancedModels()) {
            var r = dev.felle.optimizations.render.gpu.GpuInstancedModelRenderer.instance();
            out.add(String.format(Locale.ROOT, "  gpu_instanced_models: %d submits on GPU, %d vanilla fallback, %d part instances, %d quads eliminated, %d draws",
                r.submitsAdmitted(), r.submitsFallback(), r.partInstancesEmitted(), r.quadsEliminated(), r.drawCalls()));
        }
        if (dev.felle.optimizations.core.ExperimentalFlags.gpuInstancedShadows()) {
            var items = dev.felle.optimizations.render.gpu.GpuInstancedItemRenderer.forLane(dev.felle.optimizations.render.gpu.GpuLane.SUN_SHADOW);
            var models = dev.felle.optimizations.render.gpu.GpuInstancedModelRenderer.forLane(dev.felle.optimizations.render.gpu.GpuLane.SUN_SHADOW);
            out.add(String.format(Locale.ROOT, "  gpu_instanced_shadows: %d sun-shadow prepares, %d item + %d model submits on GPU, %d draws%s",
                dev.felle.optimizations.render.gpu.GpuDispatcherScope.shadowPrepares(), items.submitsAdmitted(),
                models.submitsAdmitted(), items.instancedDrawCalls() + models.drawCalls(),
                items.disabledByError() ? " (ITEMS DISABLED BY ERROR)" : ""));
        }
        if (dev.felle.optimizations.core.ExperimentalFlags.gpuInstancedReflections()) {
            var items = dev.felle.optimizations.render.gpu.GpuInstancedItemRenderer.forLane(dev.felle.optimizations.render.gpu.GpuLane.REFLECTION);
            var models = dev.felle.optimizations.render.gpu.GpuInstancedModelRenderer.forLane(dev.felle.optimizations.render.gpu.GpuLane.REFLECTION);
            out.add(String.format(Locale.ROOT, "  gpu_instanced_reflections: %d reflection prepares, %d item + %d model submits on GPU",
                dev.felle.optimizations.render.gpu.GpuDispatcherScope.reflectionPrepares(), items.submitsAdmitted(), models.submitsAdmitted()));
        }
        if (dev.felle.optimizations.core.ExperimentalFlags.gpuInstancedParticles()) {
            var r = dev.felle.optimizations.render.gpu.GpuInstancedParticleRenderer.instance();
            out.add(String.format(Locale.ROOT, "  gpu_instanced_particles: %d particles expanded on GPU, %d draws",
                r.particlesExpandedOnGpu(), r.drawCalls()));
        }
        if (dev.felle.optimizations.core.ExperimentalFlags.anyPackedParticles()) {
            out.add(String.format(Locale.ROOT, "  packed_particles admitted: town %d, crit %d, totem %d, explode %d; direct bridge %d particles, %d fallback drains",
                dev.felle.optimizations.render.particle.DirectPackedParticleBridge.admittedTown,
                dev.felle.optimizations.render.particle.DirectPackedParticleBridge.admittedCrit,
                dev.felle.optimizations.render.particle.DirectPackedParticleBridge.admittedTotem,
                dev.felle.optimizations.render.particle.DirectPackedParticleBridge.admittedExplode,
                dev.felle.optimizations.render.particle.DirectPackedParticleBridge.directParticles(),
                dev.felle.optimizations.render.particle.DirectPackedParticleBridge.fallbackDrains()));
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
