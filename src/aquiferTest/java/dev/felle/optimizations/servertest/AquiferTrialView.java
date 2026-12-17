package dev.felle.optimizations.servertest;

/** Exists only on test owners inside the isolated Fabric server. */
public interface AquiferTrialView {
    void fellesopt$rankTrial(boolean active);
    long fellesopt$rankHits();
    long fellesopt$rankMisses();
}
