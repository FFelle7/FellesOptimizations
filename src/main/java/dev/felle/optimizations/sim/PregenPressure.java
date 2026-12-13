package dev.felle.optimizations.sim;

/** Optional operator-job admission guard. Never modifies the queues or work already in flight. */
final class PregenPressure {
    private int lastQueue = -1;
    private boolean memoryStop;
    private int ramp;
    private int limit = 1;
    private boolean paused;
    private boolean floorAllowed;
    private long cuts, stops, raises, windows;

    void sample(long p95, int queued, long used, long max, int ceiling) {
        windows++;
        limit = Math.max(1, Math.min(ceiling,limit));
        boolean valid = used >= 0 && max > 0 && used <= max && queued >= 0;
        if (valid) {
            // Retain a reserve between GC cycles. Require more free memory to resume than to stop.
            long free = max - used;
            if (free < max / 10) memoryStop = true;
            else if (free >= max / 5) memoryStop = false;
        }
        boolean rising = lastQueue >= 0 && queued > lastQueue;
        boolean draining = queued == 0 || lastQueue > queued;
        lastQueue = queued;
        boolean crowded = !valid || memoryStop || rising || queued > 16 || max-used < max/5;
        paused = !valid || memoryStop || p95 >= 50_000_000L;
        floorAllowed = !crowded;
        if (paused) stops++;
        if (crowded || p95 >= 40_000_000L) {
            if (limit > 1) cuts++;
            limit = Math.max(1,limit/2);
            ramp = 0;
        } else if (draining && p95 > 0 && p95 < 35_000_000L) {
            if (++ramp == 5) {
                if (limit < ceiling) {
                    limit++;
                    raises++;
                }
                ramp = 0;
            }
        } else {
            ramp = 0;
        }
    }

    boolean paused() { return paused; }
    boolean floorAllowed() { return floorAllowed; }
    int limit() { return limit; }

    @Override public String toString() {
        return "samples="+windows+" raises="+raises+" cuts="+cuts+" stops="+stops+" last="+limit;
    }
}
