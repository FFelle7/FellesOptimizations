package dev.felle.optimizations.render;

import dev.felle.optimizations.core.Features;

/**
 * Particles look up the light at their block every frame. Light only changes when the light engine runs, which
 * happens between ticks, so one lookup per block and tick gives the same picture. Render thread only.
 */
public final class ParticleLightCache {
    public static long hits, misses;

    private ParticleLightCache() {}

    public static boolean active() { return Features.PARTICLE_LIGHT_CACHE.active(); }
}
