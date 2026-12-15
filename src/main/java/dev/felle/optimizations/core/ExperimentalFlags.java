package dev.felle.optimizations.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Startup-loaded optimization switches read from the optional {@code "experimental"} block of
 * {@code config/fellesoptimizations.json} (or overridden via {@code -Dfellesopt.*=true|false} JVM properties).
 *
 * <p>Verified, pure-Java lossless optimizations ({@code cow_light_storage}, {@code directional_chunk_send},
 * {@code smooth_light_updates}, {@code fast_worldgen}, {@code empty_section_collision}, {@code smooth_autosave})
 * default to {@code true} and can be individually disabled via config or JVM property. All remaining experimental
 * switches default to {@code false}. Every switch is forced {@code false} in safe mode.
 */
public final class ExperimentalFlags {
    public static final String GPU_INSTANCED_ITEMS = "gpu_instanced_items";
    public static final String GPU_INSTANCED_MODELS = "gpu_instanced_models";
    public static final String GPU_INSTANCED_PARTICLES = "gpu_instanced_particles";
    public static final String GPU_INSTANCED_SHADOWS = "gpu_instanced_shadows";
    public static final String GPU_INSTANCED_REFLECTIONS = "gpu_instanced_reflections";
    public static final String PACKED_TOWN_PARTICLES = "packed_town_particles";
    public static final String PACKED_CRIT_PARTICLES = "packed_crit_particles";
    public static final String PACKED_TOTEM_PARTICLES = "packed_totem_particles";
    public static final String PACKED_EXPLODE_PARTICLES = "packed_explode_particles";
    public static final String DIRECT_PACKED_PARTICLE_BRIDGE = "direct_packed_particle_bridge";
    public static final String SMOOTH_LIGHT_UPDATES = "smooth_light_updates";
    public static final String FAST_WORLDGEN = "fast_worldgen";
    public static final String PARALLEL_WORLDGEN = "parallel_worldgen";
    public static final String SHARED_CHUNK_SECTIONS = "shared_chunk_sections";
    public static final String SHARED_CHUNK_LIGHT = "shared_chunk_light";
    public static final String EMPTY_SECTION_COLLISION = "empty_section_collision";
    public static final String BULK_PALETTE_WRITE = "bulk_palette_write";
    public static final String BULK_PALETTE_READ = "bulk_palette_read";
    public static final String SMOOTH_AUTOSAVE = "smooth_autosave";
    public static final String DIRECTIONAL_CHUNK_SEND = "directional_chunk_send";
    public static final String TRACE_CHUNK_PIPELINE = "trace_chunk_pipeline";
    public static final String COW_LIGHT_STORAGE = "cow_light_storage";
    public static final String FAST_ENCHANTMENT_ITER = "fast_enchantment_iter";

    private static volatile boolean cfgGpuItems;
    private static volatile boolean cfgGpuModels;
    private static volatile boolean cfgGpuParticles;
    private static volatile boolean cfgGpuShadows = true;
    private static volatile boolean cfgGpuReflections = true;
    private static volatile boolean cfgPackedTown;
    private static volatile boolean cfgPackedCrit;
    private static volatile boolean cfgPackedTotem;
    private static volatile boolean cfgPackedExplode;
    private static volatile boolean cfgDirectBridgeSet;
    private static volatile boolean cfgDirectBridge;
    private static volatile Boolean cfgSmoothLight;
    private static volatile Boolean cfgFastWorldgen;
    private static volatile boolean cfgParallelWorldgen;
    private static volatile boolean cfgSharedSections;
    private static volatile boolean cfgSharedLight;
    private static volatile Boolean cfgEmptyCollision;
    private static volatile boolean cfgBulkWrite;
    private static volatile boolean cfgBulkRead;
    private static volatile Boolean cfgSmoothAutosave;
    private static volatile Boolean cfgDirectionalChunkSend;
    private static volatile boolean cfgTraceChunks;
    private static volatile Boolean cfgCowLightStorage;
    private static volatile boolean cfgFastEnchantmentIter;

    private ExperimentalFlags() {}

    private static Map<String, Boolean> configured = Map.of();
    public static Map<String, Boolean> configured() { return configured; }

    public static Map<String, Boolean> effective() {
        var out = new java.util.LinkedHashMap<String, Boolean>();
        out.put(GPU_INSTANCED_ITEMS, gpuInstancedItems());
        out.put(GPU_INSTANCED_MODELS, gpuInstancedModels());
        out.put(GPU_INSTANCED_PARTICLES, gpuInstancedParticles());
        out.put(GPU_INSTANCED_SHADOWS, gpuInstancedShadows());
        out.put(GPU_INSTANCED_REFLECTIONS, gpuInstancedReflections());
        out.put(PACKED_TOWN_PARTICLES, packedTownParticles());
        out.put(PACKED_CRIT_PARTICLES, packedCritParticles());
        out.put(PACKED_TOTEM_PARTICLES, packedTotemParticles());
        out.put(PACKED_EXPLODE_PARTICLES, packedExplodeParticles());
        out.put(DIRECT_PACKED_PARTICLE_BRIDGE, directPackedParticleBridge());
        out.put(SMOOTH_LIGHT_UPDATES, smoothLightUpdates());
        out.put(FAST_WORLDGEN, fastWorldgen());
        out.put(PARALLEL_WORLDGEN, parallelWorldgen());
        out.put(SHARED_CHUNK_SECTIONS, sharedChunkSections());
        out.put(SHARED_CHUNK_LIGHT, sharedChunkLight());
        out.put(EMPTY_SECTION_COLLISION, emptySectionCollision());
        out.put(BULK_PALETTE_WRITE, bulkPaletteWrite());
        out.put(BULK_PALETTE_READ, bulkPaletteRead());
        out.put(SMOOTH_AUTOSAVE, smoothAutosave());
        out.put(DIRECTIONAL_CHUNK_SEND, directionalChunkSend());
        out.put(TRACE_CHUNK_PIPELINE, traceChunkPipeline());
        out.put(COW_LIGHT_STORAGE, cowLightStorage());
        out.put(FAST_ENCHANTMENT_ITER, fastEnchantmentIter());
        return out;
    }

    static void loadFromConfig(Map<String, Boolean> values) {
        configured = java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(values));
        cfgGpuItems = Boolean.TRUE.equals(values.get(GPU_INSTANCED_ITEMS));
        cfgGpuModels = Boolean.TRUE.equals(values.get(GPU_INSTANCED_MODELS));
        cfgGpuParticles = Boolean.TRUE.equals(values.get(GPU_INSTANCED_PARTICLES));
        cfgGpuShadows = !Boolean.FALSE.equals(values.get(GPU_INSTANCED_SHADOWS));
        cfgGpuReflections = !Boolean.FALSE.equals(values.get(GPU_INSTANCED_REFLECTIONS));
        cfgPackedTown = Boolean.TRUE.equals(values.get(PACKED_TOWN_PARTICLES));
        cfgPackedCrit = Boolean.TRUE.equals(values.get(PACKED_CRIT_PARTICLES));
        cfgPackedTotem = Boolean.TRUE.equals(values.get(PACKED_TOTEM_PARTICLES));
        cfgPackedExplode = Boolean.TRUE.equals(values.get(PACKED_EXPLODE_PARTICLES));
        if (values.containsKey(DIRECT_PACKED_PARTICLE_BRIDGE)) {
            cfgDirectBridgeSet = true;
            cfgDirectBridge = Boolean.TRUE.equals(values.get(DIRECT_PACKED_PARTICLE_BRIDGE));
        } else {
            cfgDirectBridgeSet = false;
            cfgDirectBridge = false;
        }
        cfgSmoothLight = values.get(SMOOTH_LIGHT_UPDATES);
        cfgFastWorldgen = values.get(FAST_WORLDGEN);
        cfgParallelWorldgen = Boolean.TRUE.equals(values.get(PARALLEL_WORLDGEN));
        cfgSharedSections = Boolean.TRUE.equals(values.get(SHARED_CHUNK_SECTIONS));
        cfgSharedLight = Boolean.TRUE.equals(values.get(SHARED_CHUNK_LIGHT));
        cfgEmptyCollision = values.get(EMPTY_SECTION_COLLISION);
        cfgBulkWrite = Boolean.TRUE.equals(values.get(BULK_PALETTE_WRITE));
        cfgBulkRead = Boolean.TRUE.equals(values.get(BULK_PALETTE_READ));
        cfgSmoothAutosave = values.get(SMOOTH_AUTOSAVE);
        cfgDirectionalChunkSend = values.get(DIRECTIONAL_CHUNK_SEND);
        cfgTraceChunks = Boolean.TRUE.equals(values.get(TRACE_CHUNK_PIPELINE));
        cfgCowLightStorage = values.get(COW_LIGHT_STORAGE);
        cfgFastEnchantmentIter = Boolean.TRUE.equals(values.get(FAST_ENCHANTMENT_ITER));
    }

    public static void resetForTests() {
        loadFromConfig(Map.of());
    }

    public static boolean gpuInstancedItems() {
        if (Boot.safeMode()) return false;
        return cfgGpuItems || Boolean.getBoolean("fellesopt.gpuInstancedItems");
    }

    public static boolean gpuInstancedModels() {
        if (Boot.safeMode()) return false;
        return cfgGpuModels || Boolean.getBoolean("fellesopt.gpuInstancedModels");
    }

    /**
     * Instancing for FellesVisuals' entity sun-shadow pass. Follows the item and model switches; turn it off alone with
     * {@code "gpu_instanced_shadows": false} or {@code -Dfellesopt.disableShadowInstancing=true}.
     */
    public static boolean gpuInstancedShadows() {
        if (!cfgGpuShadows || Boolean.getBoolean("fellesopt.disableShadowInstancing")) return false;
        return gpuInstancedItems() || gpuInstancedModels();
    }

    /** The same for the mirrored reflected-entity pass; {@code -Dfellesopt.disableReflectionInstancing=true}. */
    public static boolean gpuInstancedReflections() {
        if (!cfgGpuReflections || Boolean.getBoolean("fellesopt.disableReflectionInstancing")) return false;
        return gpuInstancedItems() || gpuInstancedModels();
    }

    public static boolean gpuInstancedParticles() {
        if (Boot.safeMode()) return false;
        return cfgGpuParticles || Boolean.getBoolean("fellesopt.gpuInstancedParticles");
    }

    public static boolean packedTownParticles() {
        if (Boot.safeMode()) return false;
        return cfgPackedTown || Boolean.getBoolean("fellesopt.packedParticles");
    }

    public static boolean packedCritParticles() {
        if (Boot.safeMode()) return false;
        return cfgPackedCrit || Boolean.getBoolean("fellesopt.packedParticles");
    }

    public static boolean packedTotemParticles() {
        if (Boot.safeMode()) return false;
        return cfgPackedTotem || Boolean.getBoolean("fellesopt.packedParticles");
    }

    public static boolean packedExplodeParticles() {
        if (Boot.safeMode()) return false;
        return cfgPackedExplode || Boolean.getBoolean("fellesopt.packedParticles");
    }

    public static boolean anyPackedParticles() {
        return packedTownParticles() || packedCritParticles() || packedTotemParticles() || packedExplodeParticles();
    }

    public static boolean directPackedParticleBridge() {
        if (Boot.safeMode()) return false;
        if (!gpuInstancedParticles() || !anyPackedParticles()) return false;
        if (Boolean.getBoolean("fellesopt.disableDirectPackedBridge")) return false;
        if (cfgDirectBridgeSet) return cfgDirectBridge;
        // Preserve existing JVM-flag benchmark behavior when both packedParticles and gpuInstancedParticles are set via -D.
        return Boolean.getBoolean("fellesopt.packedParticles");
    }

    private static boolean defaultOn(Boolean cfg, String prop) {
        if (Boot.safeMode()) return false;
        String override = System.getProperty(prop);
        if (override != null) return Boolean.parseBoolean(override);
        return !Boolean.FALSE.equals(cfg);
    }

    public static boolean smoothLightUpdates() {
        return defaultOn(cfgSmoothLight, "fellesopt.smoothLightUpdates");
    }

    public static boolean fastWorldgen() {
        return defaultOn(cfgFastWorldgen, "fellesopt.fastWorldgen");
    }

    public static boolean parallelWorldgen() {
        return !Boot.safeMode() && (cfgParallelWorldgen || Boolean.getBoolean("fellesopt.parallelWorldgen"));
    }

    public static boolean sharedChunkSections() {
        return !Boot.safeMode() && (cfgSharedSections || Boolean.getBoolean("fellesopt.sharedChunkSections"));
    }

    public static boolean sharedChunkLight() {
        return !Boot.safeMode() && (cfgSharedLight || Boolean.getBoolean("fellesopt.sharedChunkLight"));
    }

    public static boolean emptySectionCollision() {
        return defaultOn(cfgEmptyCollision, "fellesopt.emptySectionCollision");
    }

    public static boolean bulkPaletteWrite() {
        return !Boot.safeMode() && (cfgBulkWrite || Boolean.getBoolean("fellesopt.bulkPaletteWrite"));
    }

    public static boolean bulkPaletteRead() {
        return !Boot.safeMode() && (cfgBulkRead || Boolean.getBoolean("fellesopt.bulkPaletteRead"));
    }

    public static boolean smoothAutosave() {
        return defaultOn(cfgSmoothAutosave, "fellesopt.smoothAutosave");
    }

    public static boolean directionalChunkSend() {
        return defaultOn(cfgDirectionalChunkSend, "fellesopt.directionalChunkSend");
    }

    public static boolean traceChunkPipeline() {
        return !Boot.safeMode() && (cfgTraceChunks || Boolean.getBoolean("fellesopt.traceChunkPipeline"));
    }

    public static boolean cowLightStorage() {
        return defaultOn(cfgCowLightStorage, "fellesopt.cowLightStorage");
    }

    public static boolean fastEnchantmentIter() {
        return !Boot.safeMode() && (cfgFastEnchantmentIter || Boolean.getBoolean("fellesopt.fastEnchantmentIter"));
    }

    public static boolean anyGpuFeature() {
        return gpuInstancedItems() || gpuInstancedModels() || gpuInstancedParticles();
    }

    public static boolean anyEnabled() {
        return anyGpuFeature() || anyPackedParticles() || smoothLightUpdates();
    }

    public static boolean anyServerEnabled() {
        return traceChunkPipeline() || fastWorldgen() || parallelWorldgen() || sharedChunkSections() || sharedChunkLight()
            || emptySectionCollision() || bulkPaletteWrite() || bulkPaletteRead() || smoothAutosave()
            || directionalChunkSend() || cowLightStorage() || fastEnchantmentIter();
    }

    public static List<String> activeNames() {
        List<String> out = new ArrayList<>();
        if (gpuInstancedItems()) out.add(GPU_INSTANCED_ITEMS);
        if (gpuInstancedModels()) out.add(GPU_INSTANCED_MODELS);
        if (gpuInstancedParticles()) out.add(GPU_INSTANCED_PARTICLES);
        if (gpuInstancedShadows()) out.add(GPU_INSTANCED_SHADOWS);
        if (gpuInstancedReflections()) out.add(GPU_INSTANCED_REFLECTIONS);
        if (packedTownParticles()) out.add(PACKED_TOWN_PARTICLES);
        if (packedCritParticles()) out.add(PACKED_CRIT_PARTICLES);
        if (packedTotemParticles()) out.add(PACKED_TOTEM_PARTICLES);
        if (packedExplodeParticles()) out.add(PACKED_EXPLODE_PARTICLES);
        if (directPackedParticleBridge()) out.add(DIRECT_PACKED_PARTICLE_BRIDGE);
        if (smoothLightUpdates()) out.add(SMOOTH_LIGHT_UPDATES);
        return out;
    }

    public static String summary() {
        List<String> active = activeNames();
        return active.isEmpty() ? "none" : String.join(", ", active);
    }

    public static String serverSummary() {
        List<String> out = new ArrayList<>();
        if (fastWorldgen()) out.add(FAST_WORLDGEN);
        else {
            if (Boolean.getBoolean("fellesopt.fastDoFill")) out.add("fastDoFill");
            if (Boolean.getBoolean("fellesopt.fastMaterialRules")) out.add("fastMaterialRules");
            if (Boolean.getBoolean("fellesopt.fastPaletteCount")) out.add("fastPaletteCount");
        }
        if (parallelWorldgen()) out.add(PARALLEL_WORLDGEN);
        if (sharedChunkSections()) out.add(SHARED_CHUNK_SECTIONS);
        if (sharedChunkLight()) out.add(SHARED_CHUNK_LIGHT);
        if (emptySectionCollision()) out.add(EMPTY_SECTION_COLLISION);
        if (bulkPaletteWrite()) out.add(BULK_PALETTE_WRITE);
        if (bulkPaletteRead()) out.add(BULK_PALETTE_READ);
        if (smoothAutosave()) out.add(SMOOTH_AUTOSAVE);
        if (directionalChunkSend()) out.add(DIRECTIONAL_CHUNK_SEND);
        if (traceChunkPipeline()) out.add(TRACE_CHUNK_PIPELINE);
        if (cowLightStorage()) out.add(COW_LIGHT_STORAGE);
        if (fastEnchantmentIter()) out.add(FAST_ENCHANTMENT_ITER);
        return out.isEmpty() ? "none" : String.join(", ", out);
    }
}
