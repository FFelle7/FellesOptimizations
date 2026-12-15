package dev.felle.optimizations.sim.worldgen;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.felle.optimizations.core.AquiferRankCompatibility;
import dev.felle.optimizations.core.MixinGate;
import java.util.Map;
import java.util.concurrent.atomic.LongAdder;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.SharedConstants;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterLists;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.blending.Blender;

/** Qualify each private noise owner at the only supported doFill call. No shared search state. */
public final class AquiferRankScope {
    public interface Access {
        boolean fellesopt$beginRanks(AquiferRanks owner);
        void fellesopt$endRanks();
    }

    private AquiferRankScope() {}

    private static volatile MinecraftServer integrated;
    private static volatile String status = "waiting for integrated server";
    private static volatile Counts counts;
    private static boolean installed;

    private static final class Counts {
        final LongAdder attempts = new LongAdder(), completed = new LongAdder(), failed = new LongAdder();
        final LongAdder hits = new LongAdder(), misses = new LongAdder();
        final LongAdder runtime = new LongAdder(), dimension = new LongAdder(), preset = new LongAdder();
        final LongAdder chunk = new LongAdder(), aquifer = new LongAdder(), hooks = new LongAdder();
    }

    // Resolve only after a real NoiseBasedAquifer and generator have both been transformed.
    private static final class Hooks {
        static final boolean APPLIED = AquiferRankCompatibility.applied(MixinGate.decisions());
    }

    public static synchronized void install() {
        if (installed || !AquiferRankCompatibility.permitted()) return;
        installed = true;
        ServerLifecycleEvents.SERVER_STARTING.register(AquiferRankScope::start);
        ServerLifecycleEvents.START_DATA_PACK_RELOAD.register((server, resources) ->
            stop(server, "data packs reloaded, restart the world"));
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> stop(server, "server stopping"));
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> stop(server, "server stopped"));
    }

    private static void start(MinecraftServer server) {
        integrated = null;
        counts = new Counts();
        if (server.isDedicatedServer() || !server.isSingleplayer()) {
            status = "integrated singleplayer required";
        } else if (!AquiferRankCompatibility.knownPacks(server.getPackRepository().getSelectedIds())) {
            status = "unreviewed data packs";
        } else {
            status = "";
            integrated = server;
        }
    }

    private static void stop(MinecraftServer server, String reason) {
        if (server == integrated) {
            integrated = null;
            status = reason;
        }
    }

    private static boolean eligible(Counts c, NoiseBasedChunkGenerator generator, NoiseChunk noise,
                                    ChunkAccess chunk, WorldGenRegion region, Blender blender) {
        MinecraftServer server = integrated;
        if (server == null || SharedConstants.DEBUG_AQUIFERS || !WorldgenOptimizations.isRuntimeEnabled()) {
            c.runtime.increment();
            return false;
        }
        var level = region == null ? null : region.getLevel();
        if (level == null || level.dimension() != Level.OVERWORLD || level.getServer() != server
                || level.isDebug() || level.getChunkSource().getGenerator() != generator) {
            c.dimension.increment();
            return false;
        }
        var settings = generator.generatorSettings().value();
        if (!generator.stable(NoiseGeneratorSettings.OVERWORLD)
                || !(generator.getBiomeSource() instanceof MultiNoiseBiomeSource multi)
                || !multi.stable(MultiNoiseBiomeSourceParameterLists.OVERWORLD)
                || settings.defaultBlock() != Blocks.STONE.defaultBlockState()
                || settings.defaultFluid() != Blocks.WATER.defaultBlockState()
                || settings.seaLevel() != 63 || settings.aquifers().isEmpty()) {
            c.preset.increment();
            return false;
        }
        var volume = noise.volume();
        var pos = chunk.getPos();
        if (chunk.getClass() != ProtoChunk.class || chunk.getPersistedStatus() != ChunkStatus.BIOMES
                || chunk.getBelowZeroRetrogen() != null || chunk.getBlendingData() != null || blender != Blender.empty()
                || !pos.equals(region.getCenter()) || chunk.getMinY() != -64 || chunk.getHeight() != 384
                || !AquiferRankCompatibility.supportedVolume(volume.sizeX(), volume.sizeY(), volume.sizeZ(),
                        volume.stepBlockX(), volume.stepBlockY(), volume.stepBlockZ(),
                        volume.minBlockX(), volume.minBlockY(), volume.minBlockZ(),
                        pos.getMinBlockX(), pos.getMinBlockZ())) {
            c.chunk.increment();
            return false;
        }
        if (!(noise.aquifer() instanceof Aquifer.NoiseBasedAquifer)) {
            c.aquifer.increment();
            return false;
        }
        if (!(noise.aquifer() instanceof Access) || !Hooks.APPLIED) {
            c.hooks.increment();
            return false;
        }
        return true;
    }

    public static void fill(NoiseBasedChunkGenerator generator, NoiseChunk noise, ChunkAccess chunk,
                            Operation<Void> original, WorldGenRegion region, Blender blender) {
        Counts c = counts;
        if (c != null) c.attempts.increment();
        if (c == null || !eligible(c, generator, noise, chunk, region, blender)) {
            original.call(generator, noise, chunk);
            return;
        }
        Access access = (Access)noise.aquifer();
        AquiferRanks cache = new AquiferRanks();
        if (!access.fellesopt$beginRanks(cache)) {
            // In the pinned generator the owner is fresh and cannot already be in use.
            c.failed.increment();
            throw new IllegalStateException("Overlapping aquifer fills");
        }
        boolean success = false;
        try {
            original.call(generator, noise, chunk);
            success = true;
        } finally {
            access.fellesopt$endRanks();
            if (success) {
                c.completed.increment();
                c.hits.add(cache.hits);
                c.misses.add(cache.misses);
            } else {
                // Never replay a partially written chunk.
                c.failed.increment();
            }
        }
    }

    public static Map<String, Object> health() {
        if (!AquiferRankCompatibility.permitted())
            return Map.of("requested", AquiferRankCompatibility.requested(), "permitted", false,
                    "state", "disabled", "reason", AquiferRankCompatibility.reason());
        Counts c = counts;
        if (c == null) c = new Counts();
        boolean applied = AquiferRankCompatibility.applied(MixinGate.decisions());
        long hits = c.hits.sum();
        String state = c.failed.sum() > 0 ? "failed" : integrated == null ? "inactive"
                : c.hooks.sum() > 0 ? "missing hook" : c.attempts.sum() == 0 ? "waiting for fill"
                : applied && hits > 0 ? "active" : "no eligible searches";
        return Map.ofEntries(Map.entry("requested", true), Map.entry("permitted", true),
                Map.entry("state", state), Map.entry("reason", status), Map.entry("applied", applied),
                Map.entry("attempts", c.attempts.sum()), Map.entry("completed", c.completed.sum()),
                Map.entry("failed", c.failed.sum()), Map.entry("hits", hits), Map.entry("misses", c.misses.sum()),
                Map.entry("blocked", Map.of("runtime", c.runtime.sum(), "dimension", c.dimension.sum(),
                        "preset", c.preset.sum(), "chunk", c.chunk.sum(), "aquifer", c.aquifer.sum(),
                        "hooks", c.hooks.sum())));
    }
}
