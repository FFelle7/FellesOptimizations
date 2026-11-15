package dev.felle.optimizations.core;

/** How much a feature may change the game. Only SAFE features are on by default. */
public enum Tier {
    /** Looks and behaves exactly like vanilla. On by default. */
    SAFE(true),
    /** Changes the look slightly. Off by default. */
    VISUAL(false),
    /** Changes behaviour. Off by default. */
    AGGRESSIVE(false);

    public final boolean defaultOn;

    Tier(boolean defaultOn) { this.defaultOn = defaultOn; }
}
