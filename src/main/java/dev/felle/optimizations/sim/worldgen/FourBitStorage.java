package dev.felle.optimizations.sim.worldgen;

/** Snapshot 4096 nibbles into caller-owned scratch. Never return the storage array. */
public interface FourBitStorage {
    boolean fellesopt$copyFourBitWords(long[] scratch);
}
