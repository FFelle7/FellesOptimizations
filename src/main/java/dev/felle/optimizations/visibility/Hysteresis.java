package dev.felle.optimizations.visibility;

/**
 * Turns raw ray-cast results into a hide decision that can never hide something by mistake for long:
 *
 * <ul>
 *   <li>a visible result shows the target immediately;</li>
 *   <li>the target is hidden only after two hidden results in a row;</li>
 *   <li>a result older than {@link #STALE_MILLIS} counts as visible, so a stalled worker hides nothing.</li>
 * </ul>
 *
 * Written by the worker, read by the render thread. State is packed into one volatile long so a reader never sees
 * a result time from one update and a streak from another.
 */
public final class Hysteresis {
    public static final long STALE_MILLIS = 150;
    public static final int HIDE_AFTER = 2;

    /** (resultMillis << 2) | min(hiddenStreak, 3); 0 means no result yet. */
    private volatile long state;

    /** Records one ray-cast result taken at {@code nowMillis}. */
    public void report(boolean visible, long nowMillis) {
        int streak = visible ? 0 : Math.min(3, (int) (state & 3) + 1);
        state = (nowMillis << 2) | streak;
    }

    /** True when the target should be hidden at {@code nowMillis}. */
    public boolean hidden(long nowMillis) {
        long s = state;
        if (s == 0) return false;
        int streak = (int) (s & 3);
        long at = s >>> 2;
        return streak >= HIDE_AFTER && nowMillis - at <= STALE_MILLIS;
    }

    public long lastResultMillis() { return state >>> 2; }

    public void reset() { state = 0; }
}
