package dev.felle.optimizations.sim;

/** Duck interface applied by {@code SimpleBitStorageAliasMixin} to detect raw {@code long[]} alias escape. */
public interface TrackedBitStorage {
    boolean fellesopt$rawExposed();
}
