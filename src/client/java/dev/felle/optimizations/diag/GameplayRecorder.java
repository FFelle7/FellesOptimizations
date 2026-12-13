package dev.felle.optimizations.diag;

import dev.felle.optimizations.FellesOptimizationsClient;
import dev.felle.optimizations.core.ExperimentalFlags;
import dev.felle.optimizations.core.Features;
import dev.felle.optimizations.core.LunarEnv;
import dev.felle.optimizations.culling.BlockEntityCulling;
import dev.felle.optimizations.culling.EntityCulling;
import dev.felle.optimizations.render.gpu.GpuDispatcherScope;
import dev.felle.optimizations.render.gpu.GpuLane;
import dev.felle.optimizations.render.gpu.GpuInstancedItemRenderer;
import dev.felle.optimizations.render.gpu.GpuInstancedModelRenderer;
import dev.felle.optimizations.render.gpu.GpuInstancedParticleRenderer;
import dev.felle.optimizations.render.particle.DirectPackedParticleBridge;
import dev.felle.optimizations.sim.ServerGovernor;
import dev.felle.optimizations.sim.WorkerPriority;
import dev.felle.optimizations.visibility.Visibility;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.phys.Vec3;

/** Timed, moving gameplay captures. Sampling is in memory; report sorting and file I/O run after capture. */
public final class GameplayRecorder {
    public static final int DEFAULT_SECONDS = 60, MIN_SECONDS = 5, MAX_SECONDS = 600;
    private static volatile Run active;
    private static volatile boolean saving;
    private static volatile Saved lastSaved;
    private static final ExecutorService REPORTS = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "FellesOptimizations-Reports");
        thread.setDaemon(true);
        return thread;
    });

    public record Saved(Path text, Path csv, GameplayCapture.Result result, double cameraDistance, boolean featureStatesChanged) {}
    private GameplayRecorder() {}
    public static boolean running() { return active != null; }
    public static boolean busy() { return running() || saving; }
    public static Saved lastSaved() { return lastSaved; }

    public static void install() {
        for (var feature : Features.ALL) feature.onChange(() -> {
            Run r = active;
            if (r != null) r.featureStatesChanged = true;
        });
        ClientTickEvents.START_CLIENT_TICK.register(mc -> {
            Run r = active;
            if (r == null) return;
            try { r.clientTickStart = mc.level != null && !mc.isPaused() ? System.nanoTime() : 0; }
            catch (Throwable t) { fail(r, t); }
        });
        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            Run r = active;
            if (r == null) return;
            try {
                long now = System.nanoTime(), start = r.clientTickStart;
                r.clientTickStart = 0;
                if (start != 0 && !mc.isPaused()) r.capture.tick(GameplayCapture.Metric.CLIENT_TICK, now, now - start);
                if (!Features.DIAGNOSTICS.active()) finish("diagnostics became unavailable", now);
            } catch (Throwable t) { fail(r, t); }
        });
        // Fabric 4.1.9 invokes these at MinecraftServer.tickServer HEAD/TAIL. Paused integrated ticks skip it.
        ServerTickEvents.START_SERVER_TICK.register(server -> {
            Run r = active;
            if (r == null || r.server != server) return;
            try { r.serverTickStart = System.nanoTime(); }
            catch (Throwable t) { fail(r, t); }
        });
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            Run r = active;
            if (r == null || r.server != server) return;
            try {
                long now = System.nanoTime(), start = r.serverTickStart;
                r.serverTickStart = 0;
                if (start != 0) r.capture.tick(GameplayCapture.Metric.SERVER_TICK, now, now - start);
            } catch (Throwable t) { fail(r, t); }
        });
        ClientChunkEvents.CHUNK_LOAD.register((level, chunk) -> chunk(true));
        ClientChunkEvents.CHUNK_UNLOAD.register((level, chunk) -> chunk(false));
    }

    public static boolean start(int seconds, Consumer<String> out) {
        Minecraft mc = Minecraft.getInstance();
        if (busy()) { out.accept(saving ? "The previous recording is being saved." : "A gameplay recording is already running."); return false; }
        if (Bench.running()) { out.accept("Finish or cancel the fixed-camera benchmark first."); return false; }
        if (mc.level == null || mc.player == null) { out.accept("Join a world first."); return false; }
        if (!Features.DIAGNOSTICS.active()) { out.accept("Recording is unavailable: " + Features.DIAGNOSTICS.status()); return false; }
        if (seconds < MIN_SECONDS || seconds > MAX_SECONDS) { out.accept("Choose 5 to 600 seconds."); return false; }
        try {
            active = new Run(mc, seconds, out);
            out.accept("Recording gameplay for " + seconds + " seconds. Move around normally; results appear here automatically.");
            return true;
        } catch (Throwable t) { fail(active, t); return false; }
    }

    static void onFrame(long now, long frameNanos) {
        Run r = active;
        if (r == null) return;
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc.level == null) { finish("left the world", now); return; }
            Vec3 camera = mc.gameRenderer.mainCamera().position();
            if (r.lastLevel != mc.level) { r.levelChanges++; r.lastLevel = mc.level; }
            else r.cameraDistance += camera.distanceTo(r.lastCamera);
            r.lastCamera = camera;
            r.capture.frame(now, frameNanos, mc.isPaused(), mc.gui.screen() != null || mc.gui.overlay() != null, !mc.getWindow().isFocused());
            if (now >= r.nextContext) {
                r.sampleContext(mc, now);
                r.nextContext = now + 1_000_000_000L;
            }
            if (r.capture.due(now)) finish("completed", now);
            else if (r.capture.limitReached()) finish("sample memory limit reached", now);
        } catch (Throwable t) { fail(r, t); }
    }

    public static void status(Consumer<String> out) {
        Run r = active;
        out.accept(r == null ? (saving ? "Saving the gameplay report..." : "No gameplay recording is running.")
            : String.format(Locale.ROOT, "Gameplay recording: %.0f / %d seconds. Move around normally.", r.capture.elapsedSeconds(System.nanoTime()), r.seconds));
    }

    public static boolean stop() {
        if (active == null) return false;
        finish("stopped by command", System.nanoTime());
        return true;
    }
    public static void disconnected() { finish("disconnected", System.nanoTime()); }
    public static void cancel(Consumer<String> out) {
        Run r = active;
        active = null;
        if (r != null) r.capture.close(System.nanoTime());
        out.accept(r == null ? "No gameplay recording is running." : "Gameplay recording cancelled; samples discarded.");
    }

    private static void chunk(boolean loaded) {
        Run r = active;
        if (r == null) return;
        try { r.capture.chunk(System.nanoTime(), loaded); }
        catch (Throwable t) { fail(r, t); }
    }

    private static void finish(String reason, long now) {
        Run r = active;
        if (r == null) return;
        try {
            r.endHeap = usedHeap();
            r.capture.context(now, r.endHeap);
            r.capture.close(now);
            r.captureEndSnapshot(Minecraft.getInstance());
            r.gcPauses = StutterMonitor.GC_PAUSES.get() - r.gcStart;
            r.gcMicros = StutterMonitor.GC_PAUSE_MICROS.get() - r.gcMicrosStart;
            r.entitiesCulled = EntityCulling.TOTAL_CULLED.get() - r.entityStart;
            r.blockEntitiesCulled = BlockEntityCulling.TOTAL_CULLED.get() - r.blockEntityStart;
            r.endFeatures = features();
            active = null;
            saving = true;
            REPORTS.execute(() -> save(r, reason));
        } catch (Throwable t) { fail(r, t); }
    }

    private static void save(Run r, String reason) {
        try {
            GameplayCapture.Result result = r.capture.result();
            Files.createDirectories(r.directory);
            String stamp = r.started.format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS"));
            Path text = Files.createTempFile(r.directory, "record-" + stamp + "-", ".txt");
            Path csv = text.resolveSibling(text.getFileName().toString().replace(".txt", ".csv"));
            Files.writeString(csv, result.csv(r.server != null), StandardCharsets.UTF_8);
            Path raw = csv.resolveSibling(csv.getFileName().toString().replace(".csv", "-frames.csv"));
            try (var writer = Files.newBufferedWriter(raw, StandardCharsets.UTF_8)) {
                r.capture.writeFrames(writer);
            }
            Files.writeString(text, r.report(result, reason, csv), StandardCharsets.UTF_8);
            lastSaved = new Saved(text, csv, result, r.cameraDistance, r.featureStatesChanged || !r.startFeatures.equals(r.endFeatures));
            respond(r, String.format(Locale.ROOT, "Gameplay result (%.1f s): %.1f FPS, 1%% low %.1f, 0.1%% low %.1f; %d frames over 50 ms, worst %.1f ms.",
                result.seconds(), result.frames().fps(), result.frames().onePercentLowFps(), result.frames().pointOnePercentLowFps(), result.frames().over50Ms(), result.frames().maxMs()));
            respond(r, tickLine("Client", result.clientTicks(), result));
            respond(r, r.server == null ? "Server TPS/MSPT: unavailable on multiplayer servers." : tickLine("Integrated server", result.serverTicks(), result));
            respond(r, "Report written to " + text.toAbsolutePath());
            FellesOptimizationsClient.LOG.info("Gameplay recording saved: {} (timeline: {})", text, csv);
        } catch (Throwable t) {
            FellesOptimizationsClient.LOG.warn("Could not save gameplay recording", t);
            respond(r, "Could not save the gameplay recording: " + t);
        } finally { saving = false; }
    }

    private static String tickLine(String name, GameplayCapture.Timing ticks, GameplayCapture.Result result) {
        return String.format(Locale.ROOT, "%s ticks: %d, %.2f ticks/s; mean %.3f ms, p95 %.3f ms, max %.3f ms.",
            name, ticks.count(), result.rate(ticks), ticks.meanMs(), ticks.p95Ms(), ticks.maxMs());
    }

    private static void respond(Run r, String message) { Minecraft.getInstance().execute(() -> r.out.accept(message)); }
    private static void fail(Run r, Throwable t) {
        Features.DIAGNOSTICS.fail("gameplay recording", t);
        Minecraft.getInstance().execute(() -> {
            if (r != null && active == r) { active = null; r.capture.close(System.nanoTime()); }
            if (r != null) r.out.accept("Gameplay recording stopped after an error: " + t);
        });
    }

    public static void shutdown() {
        finish("game closing", System.nanoTime());
        REPORTS.shutdown();
        try { if (!REPORTS.awaitTermination(2, TimeUnit.SECONDS)) FellesOptimizationsClient.LOG.warn("Gameplay report is still being saved during shutdown"); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    private static long usedHeap() { Runtime rt = Runtime.getRuntime(); return rt.totalMemory() - rt.freeMemory(); }
    private static List<String> features() { return Features.ALL.stream().map(f -> f.id + " [" + f.tier + "]: " + f.status()).toList(); }

    private static long totalAllocatedBytes() {
        try {
            var bean = ManagementFactory.getThreadMXBean();
            if (bean instanceof com.sun.management.ThreadMXBean sun && sun.isThreadAllocatedMemorySupported()) {
                long[] ids = bean.getAllThreadIds();
                long[] bytes = sun.getThreadAllocatedBytes(ids);
                long sum = 0;
                for (long b : bytes) if (b > 0) sum += b;
                return sum;
            }
        } catch (Throwable ignored) {}
        return -1L;
    }

    private static Map<String, long[]> gcSnapshot() {
        Map<String, long[]> map = new LinkedHashMap<>();
        for (GarbageCollectorMXBean b : ManagementFactory.getGarbageCollectorMXBeans()) {
            map.put(b.getName(), new long[] {b.getCollectionCount(), b.getCollectionTime()});
        }
        return map;
    }

    private static String fellesVisualsSummary() {
        if (!FabricLoader.getInstance().isModLoaded("fellesvisuals")) return "not loaded";
        try {
            Class<?> client = Class.forName("dev.felle.visuals.FellesVisualsClient");
            Object settings = client.getMethod("settings").invoke(null);
            if (settings == null) return "loaded (settings null)";
            Class<?> s = settings.getClass();
            StringBuilder sb = new StringBuilder();
            String[] fields = {"enabled", "betterShadows", "shadowQuality", "wetReflections", "capeEnabled", "clothCape", "skyEnabled", "customSky", "weatherEnabled"};
            for (String f : fields) {
                try {
                    Object v = s.getField(f).get(settings);
                    if (sb.length() > 0) sb.append(", ");
                    sb.append(f).append('=').append(v);
                } catch (NoSuchFieldException ignored) {}
            }
            return sb.length() == 0 ? "loaded" : sb.toString();
        } catch (Throwable t) {
            return "loaded (probe failed: " + t.getClass().getSimpleName() + ")";
        }
    }

    private static String workerSummary() {
        ThreadGroup root = Thread.currentThread().getThreadGroup();
        while (root.getParent() != null) root = root.getParent();
        Thread[] threads = new Thread[root.activeCount() + 32];
        int n = root.enumerate(threads, true);
        int mainWorkers = 0, sodiumWorkers = 0, runnableWorkers = 0;
        for (int i = 0; i < n; i++) {
            Thread t = threads[i];
            if (t == null) continue;
            String name = t.getName();
            if (name.startsWith("Worker-Main-")) {
                mainWorkers++;
                if (t.getState() == Thread.State.RUNNABLE) runnableWorkers++;
            } else if (name.contains("Chunk Render Task Executor") || name.startsWith("Sodium")) {
                sodiumWorkers++;
                if (t.getState() == Thread.State.RUNNABLE) runnableWorkers++;
            }
        }
        return String.format(Locale.ROOT, "Worker-Main=%d (lowered=%d), Sodium=%d, runnable_workers=%d, visibility_passes=%d, governor=%s",
            mainWorkers, WorkerPriority.lastLoweredCount(), sodiumWorkers, runnableWorkers,
            Visibility.service().passes.get(),
            ServerGovernor.currentDistance() < 0 ? "off" : "simDist=" + ServerGovernor.currentDistance() + " (" + ServerGovernor.changeCount() + " changes)");
    }

    private static final class Run {
        final int seconds;
        final Consumer<String> out;
        final MinecraftServer server;
        final GameplayCapture capture;
        final Path directory;
        final OffsetDateTime started = OffsetDateTime.now();
        final List<String> startFeatures = features();
        final long startHeap = usedHeap(), maxHeap = Runtime.getRuntime().maxMemory();
        final long gcStart = StutterMonitor.GC_PAUSES.get(), gcMicrosStart = StutterMonitor.GC_PAUSE_MICROS.get();
        final Map<String, long[]> gcBeansStart = gcSnapshot();
        final long allocStart = totalAllocatedBytes();
        final long entityStart = EntityCulling.TOTAL_CULLED.get(), blockEntityStart = BlockEntityCulling.TOTAL_CULLED.get();
        final long mainPrepStart = GpuDispatcherScope.mainPrepares(), auxPrepStart = GpuDispatcherScope.auxiliaryPrepares();
        final long shadowPrepStart = GpuDispatcherScope.shadowPrepares();
        final long reflectionPrepStart = GpuDispatcherScope.reflectionPrepares();
        final long reflectionModelStart = GpuInstancedModelRenderer.forLane(GpuLane.REFLECTION).submitsAdmitted();
        final long reflectionItemStart = GpuInstancedItemRenderer.forLane(GpuLane.REFLECTION).submitsAdmitted();
        final long shadowItemSubmitsStart = GpuInstancedItemRenderer.forLane(GpuLane.SUN_SHADOW).submitsAdmitted();
        final long shadowItemFallbackStart = GpuInstancedItemRenderer.forLane(GpuLane.SUN_SHADOW).submitsFallback();
        final long shadowItemDrawsStart = GpuInstancedItemRenderer.forLane(GpuLane.SUN_SHADOW).instancedDrawCalls();
        final long shadowModelSubmitsStart = GpuInstancedModelRenderer.forLane(GpuLane.SUN_SHADOW).submitsAdmitted();
        final long shadowModelFallbackStart = GpuInstancedModelRenderer.forLane(GpuLane.SUN_SHADOW).submitsFallback();
        final long shadowModelDrawsStart = GpuInstancedModelRenderer.forLane(GpuLane.SUN_SHADOW).drawCalls();
        final long gpuItemSubmitsStart = GpuInstancedItemRenderer.instance().submitsAdmitted();
        final long gpuItemFallbackStart = GpuInstancedItemRenderer.instance().submitsFallback();
        final long gpuItemQuadsStart = GpuInstancedItemRenderer.instance().quadsEliminated();
        final long gpuItemDrawsStart = GpuInstancedItemRenderer.instance().instancedDrawCalls();
        final long gpuModelSubmitsStart = GpuInstancedModelRenderer.instance().submitsAdmitted();
        final long gpuModelFallbackStart = GpuInstancedModelRenderer.instance().submitsFallback();
        final long gpuModelPartsStart = GpuInstancedModelRenderer.instance().partInstancesEmitted();
        final long gpuModelDrawsStart = GpuInstancedModelRenderer.instance().drawCalls();
        final long gpuPartExpandedStart = GpuInstancedParticleRenderer.instance().particlesExpandedOnGpu();
        final long gpuPartDrawsStart = GpuInstancedParticleRenderer.instance().drawCalls();
        final long packedBridgeStart = DirectPackedParticleBridge.directParticles();
        final long packedDrainsStart = DirectPackedParticleBridge.fallbackDrains();
        final long packedTownStart = DirectPackedParticleBridge.admittedTown;
        final long packedCritStart = DirectPackedParticleBridge.admittedCrit;
        final long packedTotemStart = DirectPackedParticleBridge.admittedTotem;
        final long packedExplodeStart = DirectPackedParticleBridge.admittedExplode;
        final String environment, dimension, visualsStart, expClient, expServer;
        final int fpsLimit, renderDistance, simDistance;
        final boolean vsync;
        final Vec3 startCamPos;
        final float startYaw, startPitch, startRain, startThunder;
        ClientLevel lastLevel;
        Vec3 lastCamera;
        long clientTickStart, serverTickStart, nextContext, endHeap, gcPauses, gcMicros, entitiesCulled, blockEntitiesCulled;
        long lastAllocBytes, lastContextNanos;
        double cameraDistance, lastContextDist;
        float endRain, endThunder, peakRain;
        Vec3 endCamPos;
        float endYaw, endPitch;
        int levelChanges, peakEntities, peakChunkQueue;
        long allocEnd;
        Map<String, long[]> gcBeansEnd;
        String workersEnd, gpuItemFallbacksEnd;
        long mainPrepDelta, auxPrepDelta, gpuItemSubmitsDelta, gpuItemFallbackDelta, gpuItemQuadsDelta, gpuItemDrawsDelta;
        long gpuModelSubmitsDelta, gpuModelFallbackDelta, gpuModelPartsDelta, gpuModelDrawsDelta;
        long shadowPrepDelta, shadowItemSubmitsDelta, shadowItemFallbackDelta, shadowItemDrawsDelta;
        long shadowModelSubmitsDelta, shadowModelFallbackDelta, shadowModelDrawsDelta;
        long reflectionPrepDelta, reflectionModelDelta, reflectionItemDelta;
        long gpuPartExpandedDelta, gpuPartDrawsDelta, packedBridgeDelta, packedDrainsDelta;
        long packedTownDelta, packedCritDelta, packedTotemDelta, packedExplodeDelta;
        volatile boolean featureStatesChanged;
        List<String> endFeatures;

        Run(Minecraft mc, int seconds, Consumer<String> out) {
            this.seconds = seconds; this.out = out;
            server = mc.getSingleplayerServer();
            directory = mc.gameDirectory.toPath().resolve("fellesoptimizations");
            lastLevel = mc.level;
            dimension = lastLevel.dimension().identifier().toString();
            var cam = mc.gameRenderer.mainCamera();
            lastCamera = cam.position();
            startCamPos = lastCamera;
            endCamPos = lastCamera;
            startYaw = cam.yRot(); startPitch = cam.xRot();
            endYaw = startYaw; endPitch = startPitch;
            startRain = lastLevel.getRainLevel(1.0f);
            startThunder = lastLevel.getThunderLevel(1.0f);
            peakRain = startRain;
            fpsLimit = mc.options.framerateLimit().get(); vsync = mc.options.enableVsync().get();
            renderDistance = mc.options.getEffectiveRenderDistance();
            simDistance = mc.options.simulationDistance().get();
            visualsStart = fellesVisualsSummary();
            expClient = ExperimentalFlags.summary();
            expServer = ExperimentalFlags.serverSummary();
            environment = "Lunar: " + LunarEnv.onLunar() + ", Java: " + Runtime.version() + ", mods: "
                + FabricLoader.getInstance().getAllMods().stream().map(mod -> mod.getMetadata().getId() + "=" + mod.getMetadata().getVersion().getFriendlyString()).sorted().toList();
            long now = System.nanoTime();
            lastAllocBytes = allocStart;
            lastContextNanos = now;
            capture = new GameplayCapture(now, seconds);
            capture.context(now, startHeap);
            nextContext = now + 1_000_000_000L;
        }

        void sampleContext(Minecraft mc, long now) {
            long heap = usedHeap();
            long allocNow = totalAllocatedBytes();
            double dt = Math.max(0.05, (now - lastContextNanos) / 1e9);
            double allocMibS = (allocNow >= 0 && lastAllocBytes >= 0) ? Math.max(0, allocNow - lastAllocBytes) / (1048576.0 * dt) : -1;
            if (allocNow >= 0) lastAllocBytes = allocNow;
            double speedBps = Math.max(0, cameraDistance - lastContextDist) / dt;
            lastContextDist = cameraDistance;
            lastContextNanos = now;
            int entities = mc.level != null ? mc.level.getEntityCount() : -1;
            if (entities > peakEntities) peakEntities = entities;
            float rain = mc.level != null ? mc.level.getRainLevel(1.0f) : 0f;
            if (rain > peakRain) peakRain = rain;
            int queue = mc.level != null ? mc.level.getChunkSource().getLoadedChunksCount() : -1;
            if (queue > peakChunkQueue) peakChunkQueue = queue;
            capture.context(now, heap, allocMibS, entities, speedBps, rain, queue);
        }

        void captureEndSnapshot(Minecraft mc) {
            allocEnd = totalAllocatedBytes();
            gcBeansEnd = gcSnapshot();
            workersEnd = workerSummary();
            gpuItemFallbacksEnd = GpuInstancedItemRenderer.instance().fallbackSummary();
            if (mc != null && mc.gameRenderer != null) {
                var cam = mc.gameRenderer.mainCamera();
                endCamPos = cam.position();
                endYaw = cam.yRot(); endPitch = cam.xRot();
            }
            if (mc != null && mc.level != null) {
                endRain = mc.level.getRainLevel(1.0f);
                endThunder = mc.level.getThunderLevel(1.0f);
            }
            mainPrepDelta = GpuDispatcherScope.mainPrepares() - mainPrepStart;
            auxPrepDelta = GpuDispatcherScope.auxiliaryPrepares() - auxPrepStart;
            shadowPrepDelta = GpuDispatcherScope.shadowPrepares() - shadowPrepStart;
            reflectionPrepDelta = GpuDispatcherScope.reflectionPrepares() - reflectionPrepStart;
            reflectionModelDelta = GpuInstancedModelRenderer.forLane(GpuLane.REFLECTION).submitsAdmitted() - reflectionModelStart;
            reflectionItemDelta = GpuInstancedItemRenderer.forLane(GpuLane.REFLECTION).submitsAdmitted() - reflectionItemStart;
            shadowItemSubmitsDelta = GpuInstancedItemRenderer.forLane(GpuLane.SUN_SHADOW).submitsAdmitted() - shadowItemSubmitsStart;
            shadowItemFallbackDelta = GpuInstancedItemRenderer.forLane(GpuLane.SUN_SHADOW).submitsFallback() - shadowItemFallbackStart;
            shadowItemDrawsDelta = GpuInstancedItemRenderer.forLane(GpuLane.SUN_SHADOW).instancedDrawCalls() - shadowItemDrawsStart;
            shadowModelSubmitsDelta = GpuInstancedModelRenderer.forLane(GpuLane.SUN_SHADOW).submitsAdmitted() - shadowModelSubmitsStart;
            shadowModelFallbackDelta = GpuInstancedModelRenderer.forLane(GpuLane.SUN_SHADOW).submitsFallback() - shadowModelFallbackStart;
            shadowModelDrawsDelta = GpuInstancedModelRenderer.forLane(GpuLane.SUN_SHADOW).drawCalls() - shadowModelDrawsStart;
            gpuItemSubmitsDelta = GpuInstancedItemRenderer.instance().submitsAdmitted() - gpuItemSubmitsStart;
            gpuItemFallbackDelta = GpuInstancedItemRenderer.instance().submitsFallback() - gpuItemFallbackStart;
            gpuItemQuadsDelta = GpuInstancedItemRenderer.instance().quadsEliminated() - gpuItemQuadsStart;
            gpuItemDrawsDelta = GpuInstancedItemRenderer.instance().instancedDrawCalls() - gpuItemDrawsStart;
            gpuModelSubmitsDelta = GpuInstancedModelRenderer.instance().submitsAdmitted() - gpuModelSubmitsStart;
            gpuModelFallbackDelta = GpuInstancedModelRenderer.instance().submitsFallback() - gpuModelFallbackStart;
            gpuModelPartsDelta = GpuInstancedModelRenderer.instance().partInstancesEmitted() - gpuModelPartsStart;
            gpuModelDrawsDelta = GpuInstancedModelRenderer.instance().drawCalls() - gpuModelDrawsStart;
            gpuPartExpandedDelta = GpuInstancedParticleRenderer.instance().particlesExpandedOnGpu() - gpuPartExpandedStart;
            gpuPartDrawsDelta = GpuInstancedParticleRenderer.instance().drawCalls() - gpuPartDrawsStart;
            packedBridgeDelta = DirectPackedParticleBridge.directParticles() - packedBridgeStart;
            packedDrainsDelta = DirectPackedParticleBridge.fallbackDrains() - packedDrainsStart;
            packedTownDelta = DirectPackedParticleBridge.admittedTown - packedTownStart;
            packedCritDelta = DirectPackedParticleBridge.admittedCrit - packedCritStart;
            packedTotemDelta = DirectPackedParticleBridge.admittedTotem - packedTotemStart;
            packedExplodeDelta = DirectPackedParticleBridge.admittedExplode - packedExplodeStart;
        }

        String report(GameplayCapture.Result s, String reason, Path csv) {
            GameplayCapture.Timing f = s.frames();
            StringBuilder text = new StringBuilder("FellesOptimizations gameplay recording\n");
            text.append("Started: ").append(started).append("\nRequested: ").append(seconds).append(" s; reason: ").append(reason).append('\n');
            text.append(String.format(Locale.ROOT, "Measured wall time: %.3f s; initial dimension: %s; level changes: %d%nCamera distance: %.2f blocks%n", s.seconds(), dimension, levelChanges, cameraDistance));
            text.append(environment).append('\n').append("Render distance: ").append(renderDistance)
                .append("; Simulation distance: ").append(simDistance).append("; FPS limit: ")
                .append(fpsLimit >= 260 ? "unlimited" : Integer.toString(fpsLimit)).append("; VSync: ").append(vsync).append('\n');
            text.append("Experimental client: ").append(expClient).append("; Experimental server: ").append(expServer).append('\n');
            text.append("Runtime provenance: ").append(dev.felle.optimizations.core.BuildProvenance.summary()).append('\n');
            text.append("FellesVisuals: ").append(visualsStart).append('\n');
            text.append(String.format(Locale.ROOT, "Camera: start (%.1f, %.1f, %.1f yaw=%.1f pitch=%.1f) -> end (%.1f, %.1f, %.1f yaw=%.1f pitch=%.1f), avg speed %.2f blocks/s%n",
                startCamPos.x, startCamPos.y, startCamPos.z, startYaw, startPitch,
                endCamPos.x, endCamPos.y, endCamPos.z, endYaw, endPitch, s.seconds() > 0 ? cameraDistance / s.seconds() : 0));
            text.append(String.format(Locale.ROOT, "Weather: rain %.2f -> %.2f (peak %.2f), thunder %.2f -> %.2f%n",
                startRain, endRain, peakRain, startThunder, endThunder));
            text.append(String.format(Locale.ROOT, "%nFrames: %d; mean %.2f FPS; 1%% low %.2f; 0.1%% low %.2f%nFrame times: mean %.3f ms; median %.3f; p95 %.3f; p99 %.3f; max %.3f%nFrames over 50 ms: %d; over 100 ms: %d%n",
                f.count(), f.fps(), f.onePercentLowFps(), f.pointOnePercentLowFps(), f.meanMs(), f.medianMs(), f.p95Ms(), f.p99Ms(), f.maxMs(), f.over50Ms(), f.over100Ms()));
            text.append(tickLine("Client", s.clientTicks(), s)).append('\n');
            text.append(server == null ? "Server TPS/MSPT: unavailable on multiplayer servers.\n" : tickLine("Integrated server", s.serverTicks(), s) + "\n");
            text.append(String.format(Locale.ROOT, "Frame time tagged paused: %.3f s; menu/overlay: %.3f s; unfocused: %.3f s (tags may overlap)%n", s.pausedSeconds(), s.menuSeconds(), s.unfocusedSeconds()));
            text.append(String.format(Locale.ROOT, "Heap used MiB: start %.1f; end %.1f; sampled peak %.1f; maximum %.1f (no forced GC)%nGC notifications: %d; reported pause time %.3f ms (sub-ms pauses can report zero)%n",
                startHeap / 1048576.0, endHeap / 1048576.0, s.peakHeap() / 1048576.0, maxHeap / 1048576.0, gcPauses, gcMicros / 1000.0));
            if (allocStart >= 0 && allocEnd >= allocStart && s.seconds() > 0) {
                double mib = (allocEnd - allocStart) / 1048576.0;
                text.append(String.format(Locale.ROOT, "Allocation rate (all JVM threads): %.1f MiB total (%.1f MiB/s)%n", mib, mib / s.seconds()));
            }
            if (gcBeansEnd != null && !gcBeansEnd.isEmpty()) {
                StringBuilder gcLine = new StringBuilder("GC collectors:");
                for (var e : gcBeansEnd.entrySet()) {
                    long[] before = gcBeansStart.getOrDefault(e.getKey(), new long[2]);
                    long dc = e.getValue()[0] - before[0], dt = e.getValue()[1] - before[1];
                    gcLine.append(String.format(Locale.ROOT, " [%s: +%d runs, +%d ms]", e.getKey(), dc, dt));
                }
                text.append(gcLine).append('\n');
            }
            text.append("Workers: ").append(workersEnd).append('\n');
            text.append("Client chunks loaded: ").append(s.loadedChunks()).append("; unloaded: ").append(s.unloadedChunks())
                .append("; peak loaded chunks: ").append(peakChunkQueue).append("; peak entities: ").append(peakEntities).append('\n');
            text.append(ChunkVisibilityLatency.summary()).append('\n');
            text.append("Culled entity-frame decisions: ").append(entitiesCulled).append("; block-entity-frame decisions: ").append(blockEntitiesCulled).append('\n');
            text.append(String.format(Locale.ROOT, "GPU & Packed admission delta: scope(main=%d, aux_vanilla=%d); items(gpu=%d, fb=%d, quads=%d, draws=%d, reasons=%s); models(gpu=%d, fb=%d, parts=%d, draws=%d); particles(gpu=%d, draws=%d); packed(town=%d, crit=%d, totem=%d, explode=%d, bridge=%d, drains=%d)%n",
                mainPrepDelta, auxPrepDelta, gpuItemSubmitsDelta, gpuItemFallbackDelta, gpuItemQuadsDelta, gpuItemDrawsDelta, gpuItemFallbacksEnd,
                gpuModelSubmitsDelta, gpuModelFallbackDelta, gpuModelPartsDelta, gpuModelDrawsDelta,
                gpuPartExpandedDelta, gpuPartDrawsDelta,
                packedTownDelta, packedCritDelta, packedTotemDelta, packedExplodeDelta, packedBridgeDelta, packedDrainsDelta));
            text.append("GPU model fallback submits since launch: main=")
                .append(GpuInstancedModelRenderer.instance().fallbackSummary()).append("; sun-shadow=")
                .append(GpuInstancedModelRenderer.forLane(GpuLane.SUN_SHADOW).fallbackSummary()).append('\n');
            text.append(String.format(Locale.ROOT, "GPU reflection lane delta: prepares=%d; items(gpu=%d); models(gpu=%d)%n",
                reflectionPrepDelta, reflectionItemDelta, reflectionModelDelta));
            text.append(String.format(Locale.ROOT, "GPU sun-shadow lane delta: prepares=%d; items(gpu=%d, fb=%d, draws=%d); models(gpu=%d, fb=%d, draws=%d)%n",
                shadowPrepDelta, shadowItemSubmitsDelta, shadowItemFallbackDelta, shadowItemDrawsDelta,
                shadowModelSubmitsDelta, shadowModelFallbackDelta, shadowModelDrawsDelta));
            text.append("\nFeatures at start:\n").append(String.join("\n", startFeatures)).append('\n');
            if (featureStatesChanged || !startFeatures.equals(endFeatures)) text.append("Features changed during the recording; final states:\n").append(String.join("\n", endFeatures)).append('\n');
            text.append("\nOne-second timeline CSV: ").append(csv.toAbsolutePath()).append('\n');
            text.append(String.format(Locale.ROOT,
                "Foreground gameplay: %d frames, p95 %.3f ms, p99 %.3f ms. Focus/menu boundary intervals excluded.%n",
                s.foregroundFrames().count(), s.foregroundFrames().p95Ms(), s.foregroundFrames().p99Ms()));
            text.append("All complete measured frames are retained, including stalls and menus. A final stalled frame may extend the requested duration.\n");
            text.append("Tick timings measure work between Fabric tick callbacks; tick rates use measured wall time and include the effect of pauses. Remote server ticks are not inferred from client ticks.\n");
            text.append("This run keeps the current feature settings. Compare recordings on the same route with the same settings and frame cap.\n");
            return text.toString();
        }
    }
}
