package dev.felle.optimizations.sim;

import dev.felle.optimizations.FellesOptimizationsClient;
import dev.felle.optimizations.core.Features;
import dev.felle.optimizations.core.Setting;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.server.MinecraftServer;

/**
 * Singleplayer only (AGGRESSIVE tier, off by default): while the integrated server cannot keep 20 ticks per second,
 * lowers the simulation distance one step at a time, and raises it back to the player's own setting once ticks are
 * fast again. Vanilla only re-applies the option when the player changes it, so our value sticks until then.
 * Runs on the integrated server thread.
 */
public final class ServerGovernor {
    private static final GovernorPolicy POLICY = new GovernorPolicy();
    private static boolean lowered;
    private static volatile int configuredDistance = 12;
    private static volatile int current = -1;
    private static volatile int changes;

    private ServerGovernor() {}

    public static void setConfiguredDistance(int distance) { configuredDistance = distance; }

    public static void onServerTick(MinecraftServer server) {
        if (!(server instanceof IntegratedServer)) return;
        try {
            int configured = Math.max(2, configuredDistance);
            int now = server.getPlayerList().getSimulationDistance();
            if (!Features.SERVER_GOVERNOR.active()) {
                if (lowered) {
                    server.getPlayerList().setSimulationDistance(configured);
                    lowered = false;
                    POLICY.reset();
                    FellesOptimizationsClient.LOG.info("FellesOptimizations governor off: simulation distance back to {}", configured);
                }
                current = -1;
                return;
            }
            if (server.getTickCount() % 20 != 0) return;
            double averageMs = server.getAverageTickTimeNanos() / 1_000_000.0;
            int next = POLICY.decide(now, configured, Setting.GOVERNOR_MIN_DISTANCE.get(), averageMs, System.currentTimeMillis());
            if (next != now) {
                server.getPlayerList().setSimulationDistance(next);
                changes++;
                FellesOptimizationsClient.LOG.info("FellesOptimizations governor: ticks average {} ms, simulation distance {} -> {}",
                    String.format(java.util.Locale.ROOT, "%.1f", averageMs), now, next);
            }
            lowered = next < configured;
            current = next;
        } catch (Throwable t) {
            Features.SERVER_GOVERNOR.fail("governor", t);
        }
    }

    public static void onServerStopped() {
        lowered = false;
        current = -1;
        POLICY.reset();
    }

    /** The distance the governor last set, or -1 when it is not steering. */
    public static int currentDistance() { return current; }

    public static int changeCount() { return changes; }
}
