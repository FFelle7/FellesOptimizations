package dev.felle.optimizations;

import dev.felle.optimizations.core.Boot;
import dev.felle.optimizations.core.CompatCapabilities;
import dev.felle.optimizations.core.ExperimentalFlags;
import dev.felle.optimizations.core.Feature;
import dev.felle.optimizations.core.Features;
import dev.felle.optimizations.core.LunarEnv;
import dev.felle.optimizations.diag.ChunkVisibilityLatency;
import dev.felle.optimizations.diag.FellesOptCommand;
import dev.felle.optimizations.diag.ClientChunkTrace;
import dev.felle.optimizations.diag.GameplayRecorder;
import dev.felle.optimizations.diag.JvmAdvisor;
import dev.felle.optimizations.diag.PerformancePreset;
import dev.felle.optimizations.diag.StatsReport;
import dev.felle.optimizations.diag.StutterMonitor;
import dev.felle.optimizations.hud.LocatorBarOptimizer;
import dev.felle.optimizations.render.DistantAnimation;
import dev.felle.optimizations.render.ItemFaces;
import dev.felle.optimizations.render.MapColorMirror;
import dev.felle.optimizations.render.RenderTypeInfo;
import dev.felle.optimizations.render.TextureOpacity;
import dev.felle.optimizations.render.gpu.GpuInstancedItemRenderer;
import dev.felle.optimizations.render.gpu.GpuInstancedModelRenderer;
import dev.felle.optimizations.render.gpu.GpuInstancedParticleRenderer;
import dev.felle.optimizations.render.gpu.InstancedEntityPipeline;
import dev.felle.optimizations.render.gpu.InstancedItemPipeline;
import dev.felle.optimizations.render.gpu.InstancedParticlePipeline;
import dev.felle.optimizations.sim.ClientTicks;
import net.minecraft.server.packs.resources.ReloadableResourceManager;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import dev.felle.optimizations.sim.ServerGovernor;
import dev.felle.optimizations.sim.WorkerPriority;
import dev.felle.optimizations.visibility.Visibility;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelExtractionEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class FellesOptimizationsClient implements ClientModInitializer {
    public static final String MOD_ID = "fellesoptimizations";
    public static final Logger LOG = LoggerFactory.getLogger("FellesOptimizations");

    @Override
    public void onInitializeClient() {
        // Normally the mixin gate has already booted; this covers a launch where no mixin config was read.
        dev.felle.optimizations.render.shader.StackGuard.prepare("render thread init");
        FabricLoader loader = FabricLoader.getInstance();
        Boot.init(loader.getConfigDir(), loader::isModLoaded);
        if (!Boot.safeMode() && Boolean.parseBoolean(System.getProperty("fellesopt.shaderDiskCache", "true"))) {
            dev.felle.optimizations.render.shader.ShaderTranslations.configureDiskCache(
                loader.getGameDir().resolve("cache").resolve("fclient-shaders").resolve("v1"));
        }
        LOG.info("FellesOptimizations loaded ({}, Sodium {})", LunarEnv.onLunar() ? "Lunar Client" : "Fabric",
            loader.isModLoaded("sodium") ? "present" : "absent");

        if (ExperimentalFlags.gpuInstancedItems() || Boolean.getBoolean("fellesopt.xg2")) {
            InstancedItemPipeline.ensureRegistered();
        }
        if (ExperimentalFlags.gpuInstancedModels() || Boolean.getBoolean("fellesopt.xg5")) {
            InstancedEntityPipeline.registerIfEnabled();
        }
        if (ExperimentalFlags.gpuInstancedParticles() || Boolean.getBoolean("fellesopt.p2")) {
            InstancedParticlePipeline.ensureRegistered();
        }
        LOG.info("FellesOptimizations experimental beta features: {}", ExperimentalFlags.summary());
        if (Features.DIAGNOSTICS.gateOpen()) StutterMonitor.install();
        GameplayRecorder.install();

        boolean traceChunks = ExperimentalFlags.traceChunkPipeline();
        LevelExtractionEvents.END_EXTRACTION.register(context -> {
            Visibility.endExtraction();
            var mc = net.minecraft.client.Minecraft.getInstance();
            if (traceChunks && mc.levelRenderer != null && mc.level != null) {
                // Vanilla compares elapsed upload time with this duration. Sodium 0.9.2 checks section readiness.
                long fadeMillis = net.minecraft.util.Util.toMillis(mc.options.chunkSectionFadeInTime().get());
                net.minecraft.core.BlockPos.MutableBlockPos probePos = new net.minecraft.core.BlockPos.MutableBlockPos();
                ChunkVisibilityLatency.pollFirstVisible((cx, by, cz) -> {
                    int bx = (cx << 4) + 8;
                    int bz = (cz << 4) + 8;
                    probePos.set(bx, by, bz);
                    return mc.levelRenderer.isSectionCompiledAndVisible(probePos, fadeMillis);
                }, (cx, cz) -> {
                    var src = mc.level.getChunkSource();
                    return src.hasChunk(cx - 1, cz - 1) && src.hasChunk(cx, cz - 1) && src.hasChunk(cx + 1, cz - 1)
                        && src.hasChunk(cx - 1, cz) && src.hasChunk(cx + 1, cz)
                        && src.hasChunk(cx - 1, cz + 1) && src.hasChunk(cx, cz + 1) && src.hasChunk(cx + 1, cz + 1);
                });
            }
        });
        ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register((client, level) -> {
            DistantAnimation.invalidate();
            MapColorMirror.clear();
            dev.felle.optimizations.culling.EntityCulling.resetLevel();
            dev.felle.optimizations.culling.EntityBudget.resetLevel();
            Visibility.trackLevel(level);
            ClientChunkTrace.reset();
            ChunkVisibilityLatency.reset();
            if (ExperimentalFlags.gpuInstancedItems()) GpuInstancedItemRenderer.instance().invalidateWorldOrResources();
            if (ExperimentalFlags.gpuInstancedModels()) GpuInstancedModelRenderer.instance().invalidateWorldOrResources();
        });
        ClientChunkEvents.CHUNK_LOAD.register((level, chunk) -> {
            Visibility.onChunkLoad(level, chunk);
            if (!traceChunks) return;
            int surfaceY = Math.max(level.getMinY(), chunk.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE, 8, 8) - 1);
            ChunkVisibilityLatency.onClientChunkInstalled(chunk.getPos().pack(), surfaceY);
        });
        ClientChunkEvents.CHUNK_UNLOAD.register((level, chunk) -> {
            Visibility.onChunkUnload(level, chunk);
            if (traceChunks) ChunkVisibilityLatency.onClientChunkUnloaded(chunk.getPos().pack());
        });
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            GameplayRecorder.disconnected();
            dev.felle.optimizations.culling.EntityCulling.resetLevel();
            dev.felle.optimizations.culling.EntityBudget.resetLevel();
            Visibility.onDisconnect();
            clearRenderCaches();
        });
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, context) -> FellesOptCommand.register(dispatcher));
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            ClientTicks.advance();
            ServerGovernor.setConfiguredDistance(client.options.simulationDistance().get());
            WorkerPriority.tick();
        });
        // Singleplayer only: the integrated server runs in this JVM.
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            ServerGovernor.onServerTick(server);
        });
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            ServerGovernor.onServerStopped();
            dev.felle.optimizations.sim.worldgen.WorldgenOptimizations.bumpDensityPoolEpoch();
            dev.felle.optimizations.sim.worldgen.ParallelWorldgenScheduler.clearAll();
        });

        // Back-face skipping on model cubes needs Sodium's cuboid writer.
        Features.MODEL_BACKFACE_CULLING.withCondition(() -> CompatCapabilities.sodiumCuboid().usable());
        ClientLifecycleEvents.CLIENT_STARTED.register(client -> {
            dev.felle.optimizations.render.gpu.HardwareProbe.captureIfAbsent();
            // Texture, model and sprite caches are only valid for one set of resource packs.
            if (client.getResourceManager() instanceof ReloadableResourceManager reloadable) {
                reloadable.registerReloadListener((ResourceManagerReloadListener) resources -> clearRenderCaches());
            }
            try {
                if (!Boot.safeMode()) PerformancePreset.recoverLegacyOptions();
            } catch (Exception error) {
                LOG.warn("Could not complete the lossless options migration. The recovery snapshots remain available.", error);
            }
            loadPendingTargets();
            if (Boot.crashGuard() != null) Boot.crashGuard().reachedMenu();
            LOG.info(StatsReport.summaryLine());
            for (String advice : JvmAdvisor.advise(JvmAdvisor.current())) LOG.info("FellesOptimizations JVM advice: {}", advice);
        });
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> {
            DistantAnimation.invalidate();
            dev.felle.optimizations.render.shader.ShaderTranslations.clearAll();
            GameplayRecorder.shutdown();
            TextureOpacity.shutdown();
            if (ExperimentalFlags.gpuInstancedItems()) GpuInstancedItemRenderer.shutdown();
            if (ExperimentalFlags.gpuInstancedModels()) GpuInstancedModelRenderer.shutdown();
            if (ExperimentalFlags.gpuInstancedParticles()) GpuInstancedParticleRenderer.shutdown();
            Visibility.service().stop();
            StutterMonitor.logSummary();
        });
    }

    private static void clearRenderCaches() {
        dev.felle.optimizations.render.shader.ShaderTranslations.clearAll();
        DistantAnimation.invalidate();
        TextureOpacity.clear();
        MapColorMirror.clear();
        RenderTypeInfo.clear();
        ItemFaces.clear();
        LocatorBarOptimizer.clear();
        GpuInstancedItemRenderer.instance().invalidateWorldOrResources();
        GpuInstancedModelRenderer.instance().invalidateWorldOrResources();
    }

    /**
     * Loads the classes our features hook that the game has not loaded yet (for example {@code ClientLevel} before the
     * first world), so every mixin is applied, and checked, before the feature summary is logged.
     */
    private static void loadPendingTargets() {
        ClassLoader cl = FellesOptimizationsClient.class.getClassLoader();
        for (Feature f : Features.ALL) {
            for (String target : f.pendingTargets()) {
                try {
                    Class.forName(target, false, cl);
                } catch (Throwable t) {
                    LOG.warn("FellesOptimizations: could not load {} for {}", target, f.id, t);
                }
            }
        }
    }
}
