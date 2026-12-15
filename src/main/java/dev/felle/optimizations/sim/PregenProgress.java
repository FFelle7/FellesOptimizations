package dev.felle.optimizations.sim;

/** Optional allowance for one operator-requested chunk during a sustained moderate overload.
 * Called once per pressure sample on the logical server thread. Never accrues a backlog. */
final class PregenProgress {
    private int moderateWindows;
    private long lastGrant;
    private long grants;
    private long pressureStops;

    boolean sample(long now, long p95, long previousTick, int pending, int queued) {
        if (p95 < 50_000_000L || p95 >= 75_000_000L || previousTick <= 0 || previousTick >= 65_000_000L
                || queued < 0 || queued > 16 || pending != 0) {
            moderateWindows = 0;
            if (p95 >= 50_000_000L) pressureStops++;
            return false;
        }
        if (++moderateWindows < 3 || grants > 0 && now - lastGrant < 3_000_000_000L) return false;
        lastGrant = now;
        moderateWindows = 0;
        grants++;
        return true;
    }

    long grants() { return grants; }
    long pressureStops() { return pressureStops; }
}
