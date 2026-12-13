package dev.felle.optimizations.sim.chunksend;

/** A queue receives viewer snapshots only from the level that owns its dispatcher. */
public interface DimensionQueue {
    void fellesopt$focus(DirectionalChunkGenFocus focus);
}
