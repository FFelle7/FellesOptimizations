package dev.felle.optimizations.sim;

import dev.felle.optimizations.FellesOptimizationsClient;
import dev.felle.optimizations.core.Setting;
import java.util.Locale;
import java.util.function.Consumer;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;

/**
 * {@code /fellesopt pregen <radius>}: generates (or loads) every chunk in a square around the player in singleplayer,
 * a few at a time, so exploring later does not have to wait for world generation. Uses vanilla's own ticket and
 * generation path on the integrated server thread; each ticket is removed as soon as its chunk is done, so the
 * chunks unload and save normally. Pauses while the server's ticks average over {@link #BUSY_MS}. Tickets of this
 * type are not saved with the world, so quitting mid-run leaves nothing behind.
 */
public final class Pregen {
    static final double BUSY_MS = 40.0;
    /**
     * Our own loading ticket: not registered, not saved with the world (no persist flag), and different from every
     * vanilla type, so it can never be mistaken for, or remove, a player's ticket. Its 5-minute timeout only counts
     * once the chunk is loaded, as a safety net in case a removal is ever missed.
     */
    static final TicketType PREGEN_TICKET = new TicketType(6000L, TicketType.FLAG_LOADING);
    private static Job job;

    private Pregen() {}

    /** Server thread. */
    public static synchronized void onServerTick(MinecraftServer server) {
        Job j = job;
        if (j == null || j.server != server) return;
        try {
            j.tick();
        } catch (Throwable t) {
            job = null;
            j.out.accept("Pre-generation stopped after an error: " + t);
            FellesOptimizationsClient.LOG.warn("FellesOptimizations pre-generation failed", t);
        }
    }

    public static synchronized boolean start(IntegratedServer server, ResourceKey<Level> dimension, int centreX, int centreZ, int radius,
                                             Consumer<String> out) {
        if (job != null) {
            out.accept("Pre-generation is already running; use /fellesopt pregen stop first.");
            return false;
        }
        job = new Job(server, dimension, centreX, centreZ, radius, out);
        out.accept(String.format(Locale.ROOT, "Pre-generating %d chunks (radius %d) around chunk %d, %d.",
            SpiralIterator.total(radius), radius, centreX, centreZ));
        return true;
    }

    public static synchronized void stop(Consumer<String> out) {
        Job j = job;
        if (j == null) {
            out.accept("Pre-generation is not running.");
            return;
        }
        job = null;
        j.server.execute(j::releaseAll);
        out.accept(String.format(Locale.ROOT, "Pre-generation stopped: %d of %d chunks done.", j.done, j.total));
    }

    public static synchronized void onServerStopped() {
        job = null;
    }

    public static synchronized String status() {
        Job j = job;
        if (j == null) return "Pre-generation is not running.";
        return String.format(Locale.ROOT, "Pre-generation: %d of %d chunks done (%.0f%%), %d in progress%s.", j.done, j.total,
            j.done * 100.0 / j.total, j.inFlight, j.paused ? ", paused while the server is busy" : "");
    }

    public static synchronized boolean running() { return job != null; }

    /** Chunks finished by the last job, for the smoke test. */
    public static volatile long lastFinished = -1;

    private static final class Job {
        final IntegratedServer server;
        final ResourceKey<Level> dimension;
        final int centreX, centreZ;
        final SpiralIterator spiral;
        final long total;
        final Consumer<String> out;
        int inFlight;
        long done;
        boolean paused;
        int nextReport = 10;
        final it.unimi.dsi.fastutil.longs.LongOpenHashSet held = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();

        Job(IntegratedServer server, ResourceKey<Level> dimension, int centreX, int centreZ, int radius, Consumer<String> out) {
            this.server = server;
            this.dimension = dimension;
            this.centreX = centreX;
            this.centreZ = centreZ;
            this.spiral = new SpiralIterator(radius);
            this.total = SpiralIterator.total(radius);
            this.out = out;
        }

        void tick() {
            ServerLevel level = server.getLevel(dimension);
            if (level == null) {
                finish("the dimension is gone");
                return;
            }
            paused = server.getAverageTickTimeNanos() / 1_000_000.0 > BUSY_MS;
            int parallel = Setting.PREGEN_PARALLEL.get();
            while (!paused && inFlight < parallel && spiral.hasNext()) {
                long offset = spiral.next();
                ChunkPos pos = new ChunkPos(centreX + SpiralIterator.unpackX(offset), centreZ + SpiralIterator.unpackZ(offset));
                inFlight++;
                held.add(pos.pack());
                level.getChunkSource().addTicketAndLoadWithRadius(PREGEN_TICKET, pos, 0)
                    .whenComplete((result, error) -> server.execute(() -> complete(level, pos)));
            }
            if (!spiral.hasNext() && inFlight == 0) finish(null);
        }

        void complete(ServerLevel level, ChunkPos pos) {
            if (held.remove(pos.pack())) level.getChunkSource().removeTicketWithRadius(PREGEN_TICKET, pos, 0);
            inFlight--;
            done++;
            if (done * 100 >= (long) nextReport * total && nextReport < 100) {
                out.accept(String.format(Locale.ROOT, "Pre-generation %d%% (%d of %d chunks).", nextReport, done, total));
                nextReport += 10;
            }
        }

        void releaseAll() {
            ServerLevel level = server.getLevel(dimension);
            if (level != null) {
                for (long key : held.toLongArray()) level.getChunkSource().removeTicketWithRadius(PREGEN_TICKET, ChunkPos.unpack(key), 0);
            }
            held.clear();
        }

        void finish(String problem) {
            synchronized (Pregen.class) {
                if (job == this) job = null;
            }
            releaseAll();
            lastFinished = done;
            out.accept(problem == null
                ? String.format(Locale.ROOT, "Pre-generation finished: %d chunks.", done)
                : "Pre-generation stopped: " + problem + ".");
        }
    }
}
