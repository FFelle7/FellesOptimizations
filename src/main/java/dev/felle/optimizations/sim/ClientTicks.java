package dev.felle.optimizations.sim;

/** Counts client ticks (also while the game is paused), for caches that are valid for one tick. Render thread. */
public final class ClientTicks {
    private static int tick;

    private ClientTicks() {}

    public static int now() { return tick; }

    public static void advance() { tick++; }
}
