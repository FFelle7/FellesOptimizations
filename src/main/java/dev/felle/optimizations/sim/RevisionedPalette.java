package dev.felle.optimizations.sim;

/** Duck interface applied by {@code PalettedContainerRevMixin} when {@code -Dfellesopt.sharedChunkSections=true}. */
public interface RevisionedPalette {
    long fellesopt$wireRevision();
    boolean fellesopt$hasExposedStorage();
}
