package dev.felle.optimizations.diag;

import dev.felle.optimizations.sim.EmptySectionCollision;
import dev.felle.optimizations.sim.SharedChunkLight;
import dev.felle.optimizations.sim.SharedChunkSections;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.server.MinecraftServer;
import net.fabricmc.loader.api.FabricLoader;

/** Optional observations from the vanilla sender, owned by the logical server thread. */
public final class ServerChunkTrace {
    public static final String PROPERTY = "fellesopt.traceServerChunks";
    private static final int CAPACITY = 4096;
    private static final ConcurrentHashMap<MinecraftServer, ServerChunkTrace> SESSIONS = new ConcurrentHashMap<>();
    private final long[] construction = new long[CAPACITY];
    private long packets, totalConstructionNanos, remotePicks, remoteUnderfilled, remoteEmpty, localPicks, localEmpty;
    private boolean recording = true;

    private ServerChunkTrace() {}

    public static boolean available() {
        return Boolean.getBoolean(PROPERTY) && !FabricLoader.getInstance().isModLoaded("vmp");
    }

    public static void start(MinecraftServer server) {
        if (available()) {
            SESSIONS.put(server, new ServerChunkTrace());
            if (SharedChunkSections.isActive()) SharedChunkSections.resetCounters();
            if (SharedChunkLight.isActive()) SharedChunkLight.resetCounters();
            if (EmptySectionCollision.enabledByFlag()) EmptySectionCollision.resetCounters();
        }
    }

    public static ServerChunkTrace active(MinecraftServer server) {
        ServerChunkTrace trace = SESSIONS.get(server);
        return trace != null && trace.recording ? trace : null;
    }

    public static void stop(MinecraftServer server) {
        ServerChunkTrace trace = SESSIONS.get(server);
        if (trace != null) trace.recording = false;
    }

    public static void clear(MinecraftServer server) { SESSIONS.remove(server); }

    public void selection(boolean local, int pending, int quota, int selected) {
        if (local) {
            localPicks++;
            if (selected == 0) localEmpty++;
        } else {
            remotePicks++;
            if (selected == 0) remoteEmpty++;
            if (selected < Math.min(pending, quota)) remoteUnderfilled++;
        }
    }

    public void constructed(long nanos) {
        construction[(int) (packets++ & (CAPACITY - 1))] = nanos;
        totalConstructionNanos += nanos;
    }

    public static String report(MinecraftServer server) {
        if (FabricLoader.getInstance().isModLoaded("vmp")) return "Vanilla sender instrumentation stands down while VMP is installed.";
        if (!available()) return "Vanilla sender instrumentation is unavailable. Restart with -D" + PROPERTY + "=true to enable it.";
        ServerChunkTrace trace = SESSIONS.get(server);
        if (trace == null) return "No server chunk trace. Use /fellesoptserver trace chunks start.";
        return trace.summary();
    }

    private String summary() {
        int count = (int) Math.min(packets, CAPACITY);
        String timing = "unavailable";
        if (count != 0) {
            long[] times = Arrays.copyOf(construction, count);
            Arrays.sort(times);
            timing = String.format(Locale.ROOT, "%.3f ms", times[(int) Math.ceil(count * 0.95) - 1] / 1e6);
        }
        String base = String.format(Locale.ROOT,
            "Vanilla chunk sender %s. Remote picks %d, quota underfills %d, empty %d. Local picks %d, empty %d. "
                + "Packet construction p95 %s (%d retained of %d). Sender-thread construction total %.3f ms. "
                + "Transport, receipt, and first visible draw are unavailable.",
            recording ? "recording" : "stopped", remotePicks, remoteUnderfilled, remoteEmpty, localPicks, localEmpty,
            timing, count, packets, totalConstructionNanos / 1e6);
        StringBuilder sb = new StringBuilder(base);
        if (SharedChunkSections.isActive()) {
            sb.append(" | ").append(SharedChunkSections.summary());
        }
        if (SharedChunkLight.isActive()) {
            sb.append(" | ").append(SharedChunkLight.summary());
        }
        if (EmptySectionCollision.enabledByFlag()) {
            sb.append(" | ").append(EmptySectionCollision.summary());
        }
        return sb.toString();
    }
}
