package dev.felle.optimizations.diag;

import com.google.gson.GsonBuilder;
import dev.felle.optimizations.compat.FakeHaxCompat;
import dev.felle.optimizations.core.*;
import dev.felle.optimizations.culling.*;
import dev.felle.optimizations.render.*;
import dev.felle.optimizations.render.gpu.*;
import dev.felle.optimizations.render.particle.DirectPackedParticleBridge;
import dev.felle.optimizations.sim.*;
import dev.felle.optimizations.sim.worldgen.WorldgenOptimizations;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import net.minecraft.client.Minecraft;

/** On-demand render-thread snapshot. No background polling and no per-frame allocation. */
public final class OptimizationHealth {
    private OptimizationHealth() {}

    private static Map<String,Object> storageSnapshot() {
        return storageSnapshot(DeviceStorage.health(), Boot.storagePreference(),
                System.getProperty("fellesopt.nvidiaStorageLab"));
    }

    /** Keep the immutable startup report separate from the preference edited during play.
     * The next request assumes unchanged launcher arguments. Hardware and safety checks still apply. */
    static Map<String,Object> storageSnapshot(Map<String,Object> device, boolean saved, String override) {
        var snapshot = new LinkedHashMap<>(device);
        // Match StorageCompatibility.request, including malformed arguments forcing the stock path.
        // Never put the raw JVM argument into an exported report.
        boolean next = override == null ? saved : Boolean.parseBoolean(override);
        String source = override == null ? "none" : next ? "on"
                : "false".equalsIgnoreCase(override) ? "off" : "invalid";
        snapshot.put("savedPreference", saved);
        snapshot.put("launcherOverride", source);
        snapshot.put("requestOnRestart", next);
        snapshot.put("restartPending", next != Boolean.TRUE.equals(device.get("requested")));
        return snapshot;
    }

    public static String storageSummary() {
        return storageSummary(storageSnapshot());
    }

    static String storageSummary(Map<String,Object> snapshot) {
        // Selection is historical. The live permit is revoked on failure or context destruction.
        boolean live = Boolean.TRUE.equals(snapshot.get("rendererLive"));
        String current;
        if (live) {
            current = "The experiment is running with persistent storage.";
        } else {
            current = Boolean.TRUE.equals(snapshot.get("selected"))
                    ? "The experiment is inactive" : "The experiment is off. Minecraft chooses storage";
            String reason = Objects.toString(snapshot.get("reason"), "");
            if (!reason.isBlank() && !"not requested".equals(reason)) current += " (" + reason + ")";
            current += ".";
        }
        String preference = Boolean.TRUE.equals(snapshot.get("savedPreference"))
                ? "Saved preference is on." : "Saved preference is off.";
        String launcher = switch (String.valueOf(snapshot.get("launcherOverride"))) {
            case "on" -> " The launcher overrides it and requests the experiment.";
            case "off" -> " The launcher overrides it and keeps the experiment off.";
            case "invalid" -> " An invalid launcher override keeps the experiment off.";
            default -> "";
        };
        String restart = "";
        if (Boolean.TRUE.equals(snapshot.get("restartPending"))) {
            if (Boolean.TRUE.equals(snapshot.get("requestOnRestart"))) restart = " Restart to request the experiment.";
            else restart = live ? " Restart to turn it off." : " Restart to clear the request.";
        }
        return current + "\n" + preference + launcher + restart;
    }

    public static List<String> export() {
        var path = Minecraft.getInstance().gameDirectory.toPath().resolve("fellesoptimizations/health.json");
        try {
            write(path);
            return List.of("Saved " + path, "Opaque geometry probe — " + FakeHaxCompat.status());
        } catch (IOException | RuntimeException e) {
            return List.of("Could not save optimization health — " + e);
        }
    }

    /** Privacy-safe summary for beta tester bug reports (no username, IP, server address, or tokens). */
    private static Map<String, Object> testerDiagnostics(net.fabricmc.loader.api.FabricLoader loader) {
        var out = new LinkedHashMap<String, Object>();
        String fclientVer = loader.getModContainer("fclient")
            .or(() -> loader.getModContainer("fellesoptimizations"))
            .map(m -> m.getMetadata().getVersion().getFriendlyString()).orElse("unknown");
        String mcVer = loader.getModContainer("minecraft")
            .map(m -> m.getMetadata().getVersion().getFriendlyString()).orElse("unknown");
        Runtime rt = Runtime.getRuntime();
        out.put("fclientVersion", fclientVer);
        out.put("minecraftVersion", mcVer);
        out.put("javaVersion", System.getProperty("java.version", "unknown"));
        out.put("javaVm", System.getProperty("java.vm.name", "unknown"));
        out.put("osName", System.getProperty("os.name", "unknown"));
        out.put("osVersion", System.getProperty("os.version", "unknown"));
        out.put("osArch", System.getProperty("os.arch", "unknown"));
        out.put("cpuCores", rt.availableProcessors());
        out.put("heapMaxMiB", rt.maxMemory() >> 20);
        out.put("heapUsedMiB", (rt.totalMemory() - rt.freeMemory()) >> 20);
        out.put("safeMode", Boot.safeMode());
        out.put("crashGuardTriggered", Boot.crashGuard() != null && Boot.crashGuard().previousLaunchFailed());
        out.put("framesRecorded", FrameClock.frames());
        out.put("stutterSpikes", StutterMonitor.DETECTOR.spikes());
        out.put("gcSpikes", StutterMonitor.DETECTOR.gcSpikes());
        out.put("gcPauses", StutterMonitor.GC_PAUSES.get());
        out.put("gcPauseMs", StutterMonitor.GC_PAUSE_MICROS.get() / 1000L);
        if (ExperimentalFlags.traceChunkPipeline()) {
            out.put("chunkPipelineSummary", ChunkVisibilityLatency.summary());
        }
        return out;
    }

    private static Map<String,Long> frames(long attempts, long admitted, long inhibited, long alternate, long tests, long culled) {
        return Map.of("attempts", attempts, "admitted", admitted, "rejected", attempts-admitted,
            "occlusionBlocked", inhibited, "alternatePass", alternate, "noLevelOrSolidCamera", attempts-admitted-inhibited-alternate,
            "tested", tests, "culled", culled);
    }

    private static Map<String,Object> resources(FencedInstanceRing ring, GpuTimestampProfiler gpu) {
        return Map.of("idlePolls", ring.idlePolls(), "busy", ring.busyFallbacks(), "oversized", ring.oversizedRejects(),
            "oldestFenceFrames", ring.oldestFenceAgeFrames(), "retiredBytes", ring.retiredBytes(),
            "gpuSamples", gpu.readySamples(), "gpuMicros", gpu.meanMicros(), "gpuDropped", gpu.droppedSamples());
    }

    private static Map<String,Object> gpu() {
        var lanes = new TreeMap<String,Object>();
        for (GpuLane lane : GpuLane.values()) {
            var i = GpuInstancedItemRenderer.forLane(lane);
            var m = GpuInstancedModelRenderer.forLane(lane);
            lanes.put(lane.name(), Map.of(
                "items", Map.of("admitted",i.submitsAdmitted(),"fallback",i.submitsFallback(),"draws",i.instancedDrawCalls(),
                    "reasons",i.fallbackSummary(),"uploadBytes",i.instanceBytesUploaded(),"failed",i.disabledByError(),
                    "resources",resources(i.ring(),i.gpuProfiler()),"quadsSaved",i.quadsEliminated()),
                "models", Map.ofEntries(
                    Map.entry("admitted",m.submitsAdmitted()), Map.entry("fallback",m.submitsFallback()),
                    Map.entry("draws",m.drawCalls()), Map.entry("reasons",m.fallbackSummary()),
                    Map.entry("uploadBytes",m.instanceBytesUploaded()), Map.entry("failed",m.disabledByError()),
                    Map.entry("resources",resources(m.ring(),m.gpuProfiler())),
                    Map.entry("parts",m.partInstancesEmitted()), Map.entry("linkedBuckets",m.linkedBuckets()),
                    Map.entry("unchangedGroups",m.untouchedGroups()), Map.entry("layeredShieldFallback",m.layeredShieldFallback()))));
        }
        var p = GpuInstancedParticleRenderer.instance();
        lanes.put("particles", Map.of("expanded",p.particlesExpandedOnGpu(),"draws",p.drawCalls(),
            "uploadBytes",p.instanceBytesUploaded(),"failed",p.disabledByError(),"resources",resources(p.ring(),p.gpuProfiler())));
        lanes.put("prepares",Map.of("main",GpuDispatcherScope.mainPrepares(),"aux",GpuDispatcherScope.auxiliaryPrepares(),
            "shadow",GpuDispatcherScope.shadowPrepares(),"reflection",GpuDispatcherScope.reflectionPrepares()));
        return lanes;
    }

    public static String state(Feature f, Map<String,Long> frames) {
        if (f.failure()!=null) return "runtime failure";
        if (f.safeModeBlocked() || f.conflictMod()!=null) return "compatibility blocked";
        if (!Boot.configured(f)) return "disabled in configuration";
        if (!f.allMixinsApplied()) return "pending mixins";
        if (!f.runtimeEnabled()) return "disabled at runtime";
        if (!f.active()) return "ineligible";
        if (frames==null) return "eligible, check counters";
        if (frames.get("attempts")==0) return "not observed";
        if (frames.get("admitted")>0) return "executed this session";
        if (frames.get("occlusionBlocked")>0) return "occlusion blocked";
        return "workload ineligible";
    }

    public static void write(Path path) throws IOException {
        var culling = Map.of(
            "entity_culling",frames(EntityCulling.attemptedFrames,EntityCulling.admittedFrames,EntityCulling.inhibitedFrames,
                EntityCulling.alternatePasses,EntityCulling.TOTAL_TESTED.get(),EntityCulling.TOTAL_CULLED.get()),
            "block_entity_culling",frames(BlockEntityCulling.attemptedFrames,BlockEntityCulling.admittedFrames,BlockEntityCulling.inhibitedFrames,
                BlockEntityCulling.alternatePasses,BlockEntityCulling.TOTAL_TESTED.get(),BlockEntityCulling.TOTAL_CULLED.get()),
            "particle_culling",frames(ParticleCulling.attemptedFrames,ParticleCulling.admittedFrames,ParticleCulling.inhibitedFrames,
                ParticleCulling.alternatePasses,ParticleCulling.TOTAL_TESTED.get(),ParticleCulling.TOTAL_CULLED.get()));
        var report = new LinkedHashMap<String,Object>();
        report.put("owner","fellesoptimizations");
        report.put("sha256",BuildProvenance.foSha256());
        report.put("occlusion",FakeHaxCompat.status());
        report.put("culling",culling);
        var features = new LinkedHashMap<String,Object>();
        for (Feature f : Features.ALL) {
            features.put(f.id, Map.of("configured",Boot.configured(f),"eligible",f.active(),"switch",f.runtimeEnabled(),
                "state",state(f,culling.get(f.id)),"reason",f.status(),"expected",f.expectedMixinCount(),
                "applied",f.appliedMixinCount(),"pending",f.pendingMixins(),"error",Objects.toString(f.failure(),"")));
        }
        var packages = new TreeMap<String,String>();
        for (Feature f : Features.ALL) if (f.mixinPackage != null) packages.put(f.id, f.mixinPackage);
        report.put("mixinPackages",packages);
        report.put("features", features);
        report.put("experimentalConfigured",ExperimentalFlags.configured());
        var eligible = new TreeMap<>(ExperimentalFlags.effective());
        var blocked = new TreeMap<String,String>();
        eligible.replaceAll((key,on) -> {
            String reason = on ? ExperimentalOwnership.blocked(key) : null;
            if (reason != null) blocked.put(key, reason);
            return on && reason == null;
        });
        report.put("experimentalEligible",eligible);
        report.put("experimentalBlocked",blocked);
        report.put("terrainCommands",TerrainCommandBatch.health());
        var loader=net.fabricmc.loader.api.FabricLoader.getInstance();
        if (ExperimentalFlags.traceChunkPipeline()) {
            report.put("traceChunkPipeline", Map.of("clientEligible",true,
                "serverEligible",!loader.isModLoaded("vmp"), "serverBlocker",loader.isModLoaded("vmp")?"vmp":""));
        }
        report.put("enterBlock", Map.of("configured",Boolean.getBoolean("fellesopt.enterBlockMiss"),
            "eligible",Boolean.getBoolean("fellesopt.enterBlockMiss") && !Boot.safeMode() && !loader.isModLoaded("lithium"),
            "misses",EnterBlockMiss.skipped.sum(), "original",EnterBlockMiss.passthrough.sum()));
        report.put("idlePollRequested",FencedInstanceRing.IDLE_POLL);
        report.put("transientMemory",dev.felle.optimizations.render.gpu.TransientMemoryPool.health());
        report.put("terrainShort",ShortIndexSupport.health());
        report.put("terrainPlanes", Map.of("capability",TerrainSupport.STATUS,"meshes",TerrainSupport.meshes.sum(),
            "candidateQuads",TerrainSupport.quads.sum(),"solidQuadsInSortedRuns",TerrainSupport.solid.sum(),
            "cutoutQuadsInSortedRuns",TerrainSupport.cutout.sum(),"fallback",TerrainSupport.fallback.sum()));
        report.put("chunkExpiry", Map.of("capability",ChunkExpirySupport.STATUS, "passes",ChunkExpirySupport.passes,
            "removed",ChunkExpirySupport.removed, "skippedTests",ChunkExpirySupport.avoided, "fallback",ChunkExpirySupport.fallbacks));
        report.put("mixins",new TreeMap<>(MixinGate.decisions()));
        if (ExperimentalFlags.anyGpuFeature()) report.put("gpu",gpu());
        if (ExperimentalFlags.anyGpuFeature() && GpuDispatcherScope.LAZY_GEAR)
            report.put("lazyGear", GpuDispatcherScope.gearHealth());
        var counts = new TreeMap<String,Long>();
        var visibility = dev.felle.optimizations.visibility.Visibility.service();
        counts.put("visibility",visibility.passes.get());
        counts.put("opacity_cube_hits",TextureOpacity.cubeHits);
        counts.put("opacity_cube_misses",TextureOpacity.cubeMisses);
        counts.put("distant_animation_half_rate",DistantAnimation.reused);
        counts.put("visibility_boxes",visibility.boxesTested.get());
        counts.put("visibility_reused",visibility.exactReuses.get());
        counts.put("visibility_raycast",visibility.rayTests.get());
        counts.put("visibility_updates",visibility.volumeUpdates.get());
        counts.put("dropped_item_lod",DroppedItemLod.REDUCED.get());
        counts.put("particle_settings",ParticleSettings.BLOCKED.get());
        counts.put("locator_bar",dev.felle.optimizations.hud.LocatorBarOptimizer.iconsDrawn);
        counts.put("locator_bar_merge",dev.felle.optimizations.hud.LocatorBarOptimizer.iconsMerged);
        counts.put("locator_bar_limit",dev.felle.optimizations.hud.LocatorBarOptimizer.iconsLimited);
        counts.put("client_push_skip",ClientPushSkip.SKIPPED.get());
        counts.put("hologram_fast_path",HologramFastPath.APPLIED.get());
        counts.put("model_backface_culling",(long)CubeCulling.facesCulled);
        counts.put("item_backface_culling",(long)ItemFaces.quadsCulled);
        counts.put("packed_town_particles",(long)DirectPackedParticleBridge.admittedTown);
        counts.put("packed_crit_particles",(long)DirectPackedParticleBridge.admittedCrit);
        counts.put("packed_totem_particles",(long)DirectPackedParticleBridge.admittedTotem);
        counts.put("packed_explode_particles",(long)DirectPackedParticleBridge.admittedExplode);
        counts.put("direct_packed_particle_bridge",DirectPackedParticleBridge.directParticles());
        counts.put("fallback_drains",DirectPackedParticleBridge.fallbackDrains());
        counts.put("empty_section_collision",EmptySectionCollision.shortCircuited());
        counts.put("collision_tests",EmptySectionCollision.checked());
        if (BulkPaletteWrite.auditedWrites() >= 0) counts.put("bulk_palette_write",BulkPaletteWrite.auditedWrites());
        counts.put("fast_worldgen",dev.felle.optimizations.sim.worldgen.WorldgenOptimizations.DO_FILL_CHUNKS.sum());
        counts.put("worldgen_reencodes",dev.felle.optimizations.sim.worldgen.WorldgenOptimizations.REENCODES.sum());
        report.put("aquiferRanks", dev.felle.optimizations.sim.worldgen.AquiferRankScope.health());
        report.put("modelBaseInstance", dev.felle.optimizations.render.gpu.GpuInstancedModelRenderer.instance().baseInstanceHealth());
        report.put("shaderTranslations", dev.felle.optimizations.render.shader.ShaderTranslations.health());
        report.put("stackGuard", dev.felle.optimizations.render.shader.StackGuard.health());
        var hwProfile = dev.felle.optimizations.render.gpu.HardwareProbe.captureIfAbsent();
        if (hwProfile != null) report.put("hardwareCapabilities", hwProfile.toHealthMap());
        report.put("testerDiagnostics", testerDiagnostics(loader));
        report.put("deviceStorage", storageSnapshot());
        report.put("advancementTriggers", AdvancementTriggerIndex.health());
        report.put("fourBitWords", Map.of("requested", WorldgenOptimizations.FOUR_BIT_REQUESTED,
            "worldgenRuntimeEnabled", WorldgenOptimizations.isRuntimeEnabled(),
            "scope", "26.3 controlled trials only",
            "storageDecision", CompatCapabilities.fourBitDecision(),
            "packMixin", MixinGate.decisions().getOrDefault(
                "dev.felle.optimizations.mixin.server.worldgen.FastPalettedReencodeMixin@net.minecraft.world.level.chunk.PalettedContainer",
                "not observed"),
            "storageMixin", MixinGate.decisions().getOrDefault(
                "dev.felle.optimizations.mixin.server.worldgen.FourBitStorageMixin@net.minecraft.util.SimpleBitStorage",
                "not observed")));
        counts.put("worldgen_four_bit_sections", WorldgenOptimizations.FOUR_BIT_SECTIONS.sum());
        counts.put("worldgen_four_bit_uniform_words", WorldgenOptimizations.FOUR_BIT_UNIFORM_WORDS.sum());
        counts.put("worldgen_four_bit_alias", WorldgenOptimizations.FOUR_BIT_ALIAS.sum());
        counts.put("worldgen_four_bit_sparse", WorldgenOptimizations.FOUR_BIT_SPARSE.sum());
        counts.put("worldgen_four_bit_unavailable", WorldgenOptimizations.FOUR_BIT_UNAVAILABLE.sum());
        if (WorkloadCounters.DETAIL) {
            counts.put("smooth_light_updates", WorkloadCounters.LIGHT_TASKS.sum());
            counts.put("fast_enchantment_iter", WorkloadCounters.ENCHANTMENT_ITERATIONS.sum());
            counts.put("slot_checks", WorkloadCounters.SLOT_MATCHES.sum());
            counts.put("slot_fallbacks", WorkloadCounters.SLOT_FALLBACKS.sum());
        }
        counts.put("bulk_palette_read",BulkPaletteRead.reads());
        counts.put("cow_light_storage",CowLightSectionSnapshot.totalSwaps());
        report.put("cowLight", Map.of(
            "swaps", CowLightSectionSnapshot.totalSwaps(),
            "dirtySections", CowLightSectionSnapshot.totalDirtySections(),
            "dirtyColumns", CowLightSectionSnapshot.totalDirtyColumns(),
            "groupsCopied", CowLightSectionSnapshot.totalGroupsCopied(),
            "retainedCopies", CowLightSectionSnapshot.totalRetainedCopies()));
        counts.put("shared_chunk_sections",SharedChunkSections.hits());
        counts.put("section_misses",SharedChunkSections.misses());
        counts.put("section_single_recipient_skips",SharedChunkSections.singleRecipientSkips());
        counts.put("shared_chunk_light",SharedChunkLight.hits());
        counts.put("light_misses",SharedChunkLight.misses());
        report.put("soloLightBypass",Map.of("requested",SharedChunkLight.soloBypassRequested(),
            "cacheActive",SharedChunkLight.isActive(), "auditRequested",SharedChunkLight.soloAuditRequested(),
            "auditLimit",SharedChunkLight.soloAuditLimit(), "auditFailure",SharedChunkLight.soloAuditFailure()));
        counts.put("light_single_recipient_skips",SharedChunkLight.singleRecipientSkips());
        counts.put("light_audit_samples",SharedChunkLight.soloAuditSamples());
        counts.put("light_audit_matches",SharedChunkLight.soloAuditMatches());
        counts.put("light_audit_bytes",SharedChunkLight.soloAuditBytes());
        counts.put("light_sky_samples",SharedChunkLight.skyDataSamples());
        counts.put("light_block_samples",SharedChunkLight.blockDataSamples());
        counts.put("light_audit_mismatches",SharedChunkLight.soloAuditMismatches());
        counts.put("light_audit_errors",SharedChunkLight.soloAuditErrors());
        counts.put("light_seals",SharedChunkLight.seals());
        counts.put("light_wire_writes",SharedChunkLight.wireFastWrites());
        counts.put("directional_gen_intra_pops", dev.felle.optimizations.sim.chunksend.DirectionalChunkGenFocus.INTRA_BUCKET_POPS.sum());
        counts.put("directional_gen_cross_pops", dev.felle.optimizations.sim.chunksend.DirectionalChunkGenFocus.CROSS_BUCKET_POPS.sum());
        counts.put("light_concurrent_skips",SharedChunkLight.concurrentSkips());
        report.put("counts",counts);
        Files.createDirectories(path.toAbsolutePath().getParent());
        Files.writeString(path,new GsonBuilder().setPrettyPrinting().create().toJson(report));
    }
}
