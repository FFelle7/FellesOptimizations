package dev.felle.optimizations.render.gpu;

/**
 * One instancing frame context. Each lane owns its instance ring and per-frame state, because a lane's frame can run
 * while another lane's frame is prepared but not yet drawn: FellesVisuals renders its sun-shadow casters inside the
 * world's main pass, between the main dispatcher's prepare and its draws. Immutable geometry is shared between lanes.
 */
public enum GpuLane {
    /** The game renderer's own feature dispatcher. Owns the shared mesh caches and may evict from them. */
    MAIN,
    /** FellesVisuals' entity sun-shadow dispatcher. Never evicts: the main frame may still reference any mesh. */
    SUN_SHADOW,
    /** FellesVisuals' mirrored reflected-entity dispatcher. Never evicts either. */
    REFLECTION
}
