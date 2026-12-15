package dev.felle.optimizations.sim;

/**
 * Decision rule for the singleplayer server governor. Pure logic, no Minecraft classes.
 *
 * <p>Lowers the simulation distance by one after ticks have averaged over {@link #SLOW_MS} for {@link #SLOW_FOR_MS},
 * raises it by one (never above the player's setting) after they averaged under {@link #FAST_MS} for
 * {@link #FAST_FOR_MS}, and waits {@link #COOLDOWN_MS} after every change so the world can settle.
 */
public final class GovernorPolicy {
    public static final double SLOW_MS = 45.0;
    public static final double FAST_MS = 30.0;
    public static final long SLOW_FOR_MS = 5_000;
    public static final long FAST_FOR_MS = 20_000;
    public static final long COOLDOWN_MS = 10_000;

    private long slowSince = -1, fastSince = -1, lastChange = Long.MIN_VALUE / 2;

    /** Returns the simulation distance to use now. */
    public int decide(int current, int configured, int minimum, double averageTickMs, long nowMs) {
        int floor = Math.min(minimum, configured);
        if (current > configured) return configured;
        if (averageTickMs > SLOW_MS) {
            fastSince = -1;
            if (slowSince < 0) slowSince = nowMs;
        } else if (averageTickMs < FAST_MS) {
            slowSince = -1;
            if (fastSince < 0) fastSince = nowMs;
        } else {
            slowSince = fastSince = -1;
        }
        if (nowMs - lastChange < COOLDOWN_MS) return current;
        if (slowSince >= 0 && nowMs - slowSince >= SLOW_FOR_MS && current > floor) {
            lastChange = nowMs;
            slowSince = -1;
            return current - 1;
        }
        if (fastSince >= 0 && nowMs - fastSince >= FAST_FOR_MS && current < configured) {
            lastChange = nowMs;
            fastSince = -1;
            return current + 1;
        }
        return current;
    }

    public void reset() {
        slowSince = fastSince = -1;
        lastChange = Long.MIN_VALUE / 2;
    }
}
