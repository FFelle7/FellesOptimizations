package dev.felle.optimizations.sim.worldgen;

/**
 * Duck interface on {@code Climate.ParameterList} exposing its lazily compiled {@link FastClimateTree} (WG-14).
 */
public interface FastClimateParameterList<T> {
    FastClimateTree<T> fellesopt$getFastTree();
}
