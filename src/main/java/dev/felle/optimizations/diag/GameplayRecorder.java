package dev.felle.optimizations.diag;

import dev.felle.optimizations.FellesOptimizationsClient;
import dev.felle.optimizations.core.Features;
import dev.felle.optimizations.core.LunarEnv;
import dev.felle.optimizations.culling.BlockEntityCulling;
import dev.felle.optimizations.culling.EntityCulling;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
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
            if (now >= r.nextContext) { r.capture.context(now, usedHeap()); r.nextContext = now + 1_000_000_000L; }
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
        final long entityStart = EntityCulling.TOTAL_CULLED.get(), blockEntityStart = BlockEntityCulling.TOTAL_CULLED.get();
        final String environment, dimension;
        final int fpsLimit, renderDistance;
        final boolean vsync;
        ClientLevel lastLevel;
        Vec3 lastCamera;
        long clientTickStart, serverTickStart, nextContext, endHeap, gcPauses, gcMicros, entitiesCulled, blockEntitiesCulled;
        double cameraDistance;
        int levelChanges;
        volatile boolean featureStatesChanged;
        List<String> endFeatures;

        Run(Minecraft mc, int seconds, Consumer<String> out) {
            this.seconds = seconds; this.out = out;
            server = mc.getSingleplayerServer();
            directory = mc.gameDirectory.toPath().resolve("fellesoptimizations");
            lastLevel = mc.level;
            dimension = lastLevel.dimension().identifier().toString();
            lastCamera = mc.gameRenderer.mainCamera().position();
            fpsLimit = mc.options.framerateLimit().get(); vsync = mc.options.enableVsync().get();
            renderDistance = mc.options.getEffectiveRenderDistance();
            environment = "Lunar: " + LunarEnv.onLunar() + ", Java: " + Runtime.version() + ", mods: "
                + FabricLoader.getInstance().getAllMods().stream().map(mod -> mod.getMetadata().getId() + "=" + mod.getMetadata().getVersion().getFriendlyString()).sorted().toList();
            long now = System.nanoTime();
            capture = new GameplayCapture(now, seconds);
            capture.context(now, startHeap);
            nextContext = now + 1_000_000_000L;
        }

        String report(GameplayCapture.Result s, String reason, Path csv) {
            GameplayCapture.Timing f = s.frames();
            StringBuilder text = new StringBuilder("FellesOptimizations gameplay recording\n");
            text.append("Started: ").append(started).append("\nRequested: ").append(seconds).append(" s; reason: ").append(reason).append('\n');
            text.append(String.format(Locale.ROOT, "Measured wall time: %.3f s; initial dimension: %s; level changes: %d%nCamera distance: %.2f blocks%n", s.seconds(), dimension, levelChanges, cameraDistance));
            text.append(environment).append('\n').append("Render distance: ").append(renderDistance).append("; FPS limit: ")
                .append(fpsLimit >= 260 ? "unlimited" : Integer.toString(fpsLimit)).append("; VSync: ").append(vsync).append('\n');
            text.append(String.format(Locale.ROOT, "%nFrames: %d; mean %.2f FPS; 1%% low %.2f; 0.1%% low %.2f%nFrame times: mean %.3f ms; median %.3f; p95 %.3f; p99 %.3f; max %.3f%nFrames over 50 ms: %d; over 100 ms: %d%n",
                f.count(), f.fps(), f.onePercentLowFps(), f.pointOnePercentLowFps(), f.meanMs(), f.medianMs(), f.p95Ms(), f.p99Ms(), f.maxMs(), f.over50Ms(), f.over100Ms()));
            text.append(tickLine("Client", s.clientTicks(), s)).append('\n');
            text.append(server == null ? "Server TPS/MSPT: unavailable on multiplayer servers.\n" : tickLine("Integrated server", s.serverTicks(), s) + "\n");
            text.append(String.format(Locale.ROOT, "Frame time tagged paused: %.3f s; menu/overlay: %.3f s; unfocused: %.3f s (tags may overlap)%n", s.pausedSeconds(), s.menuSeconds(), s.unfocusedSeconds()));
            text.append(String.format(Locale.ROOT, "Heap used MiB: start %.1f; end %.1f; sampled peak %.1f; maximum %.1f (no forced GC)%nGC notifications: %d; reported pause time %.3f ms (sub-ms pauses can report zero)%n",
                startHeap / 1048576.0, endHeap / 1048576.0, s.peakHeap() / 1048576.0, maxHeap / 1048576.0, gcPauses, gcMicros / 1000.0));
            text.append("Client chunks loaded: ").append(s.loadedChunks()).append("; unloaded: ").append(s.unloadedChunks()).append('\n');
            text.append("Culled entity-frame decisions: ").append(entitiesCulled).append("; block-entity-frame decisions: ").append(blockEntitiesCulled).append('\n');
            text.append("\nFeatures at start:\n").append(String.join("\n", startFeatures)).append('\n');
            if (featureStatesChanged || !startFeatures.equals(endFeatures)) text.append("Features changed during the recording; final states:\n").append(String.join("\n", endFeatures)).append('\n');
            text.append("\nOne-second timeline CSV: ").append(csv.toAbsolutePath()).append('\n');
            text.append("All complete measured frames are retained, including stalls and menus. A final stalled frame may extend the requested duration.\n");
            text.append("Tick timings measure work between Fabric tick callbacks; tick rates use measured wall time and include the effect of pauses. Remote server ticks are not inferred from client ticks.\n");
            text.append("This run keeps the current feature settings. Compare recordings on the same route with the same settings and frame cap.\n");
            return text.toString();
        }
    }
}
