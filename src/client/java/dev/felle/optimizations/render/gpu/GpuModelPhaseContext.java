package dev.felle.optimizations.render.gpu;

import java.util.BitSet;

/**
 * Per-frame phase context recording which {@code ModelFeatureRenderer} group indices originated from
 * {@code SubmitNodeCollection.solid}. Owned by the render thread.
 */
public final class GpuModelPhaseContext {
    private static final BitSet SOLID_MODEL_GROUPS = new BitSet(64);
    private static final BitSet TRANSLUCENT_MODEL_GROUPS = new BitSet(64);
    private static boolean ready;

    private GpuModelPhaseContext() {}

    public static void beginFrame() {
        SOLID_MODEL_GROUPS.clear();
        TRANSLUCENT_MODEL_GROUPS.clear();
        ready = false;
    }

    public static void markSolidModelGroup(int featureGroupIndex) {
        if (featureGroupIndex >= 0) SOLID_MODEL_GROUPS.set(featureGroupIndex);
    }

    public static void markTranslucentModelGroup(int featureGroupIndex) {
        if (featureGroupIndex >= 0) TRANSLUCENT_MODEL_GROUPS.set(featureGroupIndex);
    }

    public static void markReady() {
        ready = true;
    }

    public static boolean isSolidModelGroup(int featureGroupIndex) {
        return ready && featureGroupIndex >= 0 && SOLID_MODEL_GROUPS.get(featureGroupIndex);
    }

    public static boolean isTranslucentModelGroup(int featureGroupIndex) {
        return ready && featureGroupIndex >= 0 && TRANSLUCENT_MODEL_GROUPS.get(featureGroupIndex);
    }
}
