package dev.felle.optimizations.sim;

import dev.felle.optimizations.core.Boot;
import dev.felle.optimizations.core.Setting;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongIterator;
import java.util.List;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ChunkResult;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Generates chunks through vanilla tickets. All job mutation and ticket operations belong to the server thread. */
public final class Pregen {
    private static final Logger LOG = LoggerFactory.getLogger("FellesOptimizations");
    private static final ConcurrentHashMap<MinecraftServer, Job> JOBS = new ConcurrentHashMap<>();
    public static volatile long lastFinished = -1;

    private Pregen() {}

    public static void onServerTick(MinecraftServer server) {
        Job job = JOBS.get(server);
        if (job == null) return;
        try {
            job.tick();
        } catch (RuntimeException error) {
            LOG.warn("Pregen stopped after a scheduling error", error);
            job.requestStop();
        }
    }

    public static boolean start(MinecraftServer server, ResourceKey<Level> dimension, int x, int z, int radius,
                                Consumer<String> out) {
        if (!server.isSameThread()) {
            server.execute(() -> start(server, dimension, x, z, radius, out));
            return true;
        }
        ServerLevel level = server.getLevel(dimension);
        if (level == null || radius < 1 || radius > 128
            || Math.abs((long) x) + radius > 1_875_000 || Math.abs((long) z) + radius > 1_875_000) {
            out.accept("Invalid pregen dimension or radius.");
            return false;
        }
        SpiralIterator spiral = new SpiralIterator(radius);
        LongIterator positions = new LongIterator() {
            @Override public boolean hasNext() { return spiral.hasNext(); }

            @Override public long nextLong() {
                long offset = spiral.next();
                return ChunkPos.pack(x + SpiralIterator.unpackX(offset), z + SpiralIterator.unpackZ(offset));
            }
        };
        return launch(new Job(level, positions, SpiralIterator.total(radius), out));
    }

    public static boolean startRectangle(MinecraftServer server, ResourceKey<Level> dimension, int minX, int minZ,
                                         int maxX, int maxZ, Consumer<String> out) {
        if (!server.isSameThread()) {
            server.execute(() -> startRectangle(server, dimension, minX, minZ, maxX, maxZ, out));
            return true;
        }
        ServerLevel level = server.getLevel(dimension);
        if (level == null) {
            out.accept("Invalid pregen dimension.");
            return false;
        }
        try {
            ChunkRectangle positions = new ChunkRectangle(minX, minZ, maxX, maxZ);
            return launch(new Job(level, positions, positions.total, out));
        } catch (IllegalArgumentException error) {
            out.accept(error.getMessage());
            return false;
        }
    }

    private static boolean launch(Job job) {
        if (JOBS.putIfAbsent(job.server, job) != null) {
            job.out.accept("Pre-generation is already running.");
            return false;
        }
        job.out.accept("Pre-generating " + job.total + " chunks in " + job.level.dimension().identifier() + ".");
        return true;
    }

    public static void stop(MinecraftServer server, Consumer<String> out) {
        if (!server.isSameThread()) {
            server.execute(() -> stop(server, out));
            return;
        }
        Job job = JOBS.get(server);
        if (job == null) out.accept("Pre-generation is not running.");
        else {
            job.requestStop();
            if (out != job.out) out.accept(job.status);
        }
    }

    public static void onServerStopping(MinecraftServer server) {
        Job job = JOBS.get(server);
        if (job != null) {
            job.requestStop();
            for (int attempt = 0; attempt < 2 && !job.pending.isEmpty(); attempt++) job.retryReleases();
            job.publish();
        }
    }

    public static void onServerStopped(MinecraftServer server) {
        Job job = JOBS.remove(server);
        if (job != null && !job.pending.isEmpty()) {
            LOG.error("Server closed with {} unresolved nonpersistent pregen tickets", job.pending.size());
        }
    }

    public static String status(MinecraftServer server) {
        Job job = server == null ? null : JOBS.get(server);
        return job == null ? "Pre-generation is not running." : job.status;
    }

    public static boolean running(MinecraftServer server) { return server != null && JOBS.containsKey(server); }

    enum Outcome { SUCCEEDED, FAILED, CANCELLED }

    static Outcome outcome(Object result, Throwable error, long position) {
        while (error instanceof CompletionException && error.getCause() != null) error = error.getCause();
        if (error instanceof CancellationException) return Outcome.CANCELLED;
        if (error == null && result instanceof ChunkResult<?> load && load.isSuccess()
            && load.orElse(null) instanceof List<?> chunks && chunks.size() == 1
            && chunks.getFirst() instanceof LevelChunk chunk && chunk.getPos().pack() == position) {
            return Outcome.SUCCEEDED;
        }
        return Outcome.FAILED;
    }

    private static final class Pending {
        Outcome outcome;
    }

    private static final class Job {
        final ServerLevel level;
        final MinecraftServer server;
        final ServerChunkCache chunks;
        final TicketType ticket = new TicketType(6000L, TicketType.FLAG_LOADING);
        final LongIterator positions;
        final long total;
        final Consumer<String> out;
        final Long2ObjectOpenHashMap<Pending> pending = new Long2ObjectOpenHashMap<>();
        long issued, succeeded, failed, cancelled;
        boolean stopping, paused;
        int admission = Math.max(1, Math.min(Setting.PREGEN_PARALLEL.get(), Integer.getInteger("fellesopt.pregenInitialAdmission", 1))), healthyWindows;
        final PregenProgress progress = Boolean.getBoolean("fellesopt.pregenProgressFloor") && !Boot.safeMode()
            ? new PregenProgress() : null;
        final PregenPressure pressure = Boolean.getBoolean("fellesopt.pregenPressure") && !Boot.safeMode()
            ? new PregenPressure() : null;
        long nextAdmissionSample;
        boolean grant, releasePending;
        long reportedIssued = -1;
        int reportedPending;
        boolean reportedPaused, reportedStopping;
        volatile String status = "Pre-generation queued.";

        Job(ServerLevel level, LongIterator positions, long total, Consumer<String> out) {
            this.level = level;
            this.server = level.getServer();
            this.chunks = level.getChunkSource();
            this.positions = positions;
            this.total = total;
            this.out = out;
            if (pressure != null) admission = 1;
        }

        void tick() {
            if (server.getLevel(level.dimension()) != level) requestStop();
            if (releasePending) retryReleases();
            grant = false;
            if (!stopping) updateAdmission(System.nanoTime());
            int slots = Math.min(admission, Setting.PREGEN_PARALLEL.get()) - pending.size();
            if (paused) slots = grant ? 1 : 0;
            while (!stopping && slots-- > 0 && positions.hasNext()) {
                issue(ChunkPos.unpack(positions.nextLong()));
            }
            publish();
        }

        void updateAdmission(long now) {
            if (now < nextAdmissionSample) return;
            nextAdmissionSample = now + 1_000_000_000L;
            long[] times = server.getTickTimesNanos().clone();
            long previous = times.length == 0 ? 0 : times[Math.floorMod(server.getTickCount() - 1, times.length)];
            Arrays.sort(times);
            int first = 0;
            while (first < times.length && times[first] == 0) first++;
            int count = times.length - first;
            if (count < 20) return;
            long p95 = times[first + (int) Math.ceil(count * 0.95) - 1];
            if (pressure != null) {
                Runtime heap = Runtime.getRuntime();
                int queued = chunks.getPendingTasksCount();
                pressure.sample(p95, queued, heap.totalMemory()-heap.freeMemory(), heap.maxMemory(),
                    Setting.PREGEN_PARALLEL.get());
                admission = pressure.limit();
                paused = pressure.paused();
                if (progress != null && positions.hasNext()) {
                    // A veto also consumes any previous moderate-pressure streak.
                    grant = progress.sample(now,p95,previous,pending.size(),pressure.floorAllowed() ? queued : -1);
                }
                return;
            }
            paused = p95 >= 50_000_000L;
            if (progress != null && positions.hasNext()) {
                grant = progress.sample(now, p95, previous, pending.size(), chunks.getPendingTasksCount());
            }
            if (p95 >= 40_000_000L) {
                admission = Math.max(1, admission / 2);
                healthyWindows = 0;
            } else if (p95 < 35_000_000L) {
                if (++healthyWindows == 5) {
                    admission = Math.min(Setting.PREGEN_PARALLEL.get(), admission + 1);
                    healthyWindows = 0;
                }
            } else {
                healthyWindows = 0;
            }
        }

        void issue(ChunkPos pos) {
            long key = pos.pack();
            Pending entry = new Pending();
            pending.put(key, entry);
            issued++;
            try {
                chunks.addTicketAndLoadWithRadius(ticket, pos, 0).whenComplete((result, error) ->
                    server.execute(() -> settle(key, entry, outcome(result, error, key))));
            } catch (RuntimeException error) {
                LOG.warn("Could not schedule pre-generation for {}", pos, error);
                settle(key, entry, Outcome.FAILED);
            }
        }

        void settle(long key, Pending entry, Outcome result) {
            if (pending.get(key) != entry || entry.outcome != null) return;
            entry.outcome = result;
            release(key, entry);
            publish();
        }

        void release(long key, Pending entry) {
            try {
                chunks.removeTicketWithRadius(ticket, ChunkPos.unpack(key), 0);
            } catch (RuntimeException error) {
                releasePending = true;
                LOG.warn("Could not release pregen ticket for {}. Will retry.", ChunkPos.unpack(key), error);
                return;
            }
            pending.remove(key);
            switch (entry.outcome) {
                case SUCCEEDED -> succeeded++;
                case FAILED -> failed++;
                case CANCELLED -> cancelled++;
            }
        }

        void retryReleases() {
            releasePending = false;
            for (long key : pending.keySet().toLongArray()) {
                Pending entry = pending.get(key);
                if (entry.outcome != null) release(key, entry);
            }
        }

        void requestStop() {
            stopping = true;
            for (Pending entry : pending.values()) if (entry.outcome == null) entry.outcome = Outcome.CANCELLED;
            retryReleases();
            publish();
        }

        void publish() {
            if (JOBS.get(server) != this) return;
            if (reportedIssued == issued && reportedPending == pending.size()
                    && reportedPaused == paused && reportedStopping == stopping) return;
            reportedIssued = issued;
            reportedPending = pending.size();
            reportedPaused = paused;
            reportedStopping = stopping;
            status = String.format(Locale.ROOT,
                "Pre-generation: %d/%d issued, %d generated, %d failed, %d cancelled, %d in progress%s.",
                issued, total, succeeded, failed, cancelled, pending.size(),
                stopping ? " (stopping)" : paused ? " (paused)" : "");
            if ((stopping || !positions.hasNext()) && pending.isEmpty()) {
                if (progress != null) LOG.info("Pregen floor grants={} pressureStops={}", progress.grants(), progress.pressureStops());
                if (pressure != null) LOG.info("Pregen admission {}", pressure);
                lastFinished = succeeded;
                JOBS.remove(server, this);
                out.accept((stopping ? "Stopped. " : "Finished. ") + status);
            }
        }
    }
}
