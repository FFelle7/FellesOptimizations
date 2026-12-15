package dev.felle.optimizations.render.gpu;

import java.util.BitSet;

/**
 * Render-thread phase context for one {@code FeatureRenderDispatcher} frame preparation.
 *
 * <p>Records the exact {@code featureGroupIndex} values of {@code ItemFeatureRenderer} groups that originated from
 * {@code SubmitNodeCollection.solid} (non-OIT, unordered solid/cutout phase), plus the active {@code strictlyOrdered}
 * flag during each {@code prepareGroup} call.
 */
public final class GpuItemPhaseContext {
    private static final BitSet SOLID_ITEM_GROUPS = new BitSet(32);
    private static boolean currentStrictlyOrdered = true;
    private static boolean phaseContextValid;

    private GpuItemPhaseContext() {}

    public static void beginFrame() {
        SOLID_ITEM_GROUPS.clear();
        currentStrictlyOrdered = true;
        phaseContextValid = false;
    }

    public static void markSolidItemGroup(int featureGroupIndex) {
        if (featureGroupIndex >= 0) {
            SOLID_ITEM_GROUPS.set(featureGroupIndex);
        }
    }

    public static void markReady() {
        phaseContextValid = true;
    }

    public static boolean isSolidItemGroup(int featureGroupIndex) {
        return phaseContextValid && featureGroupIndex >= 0 && SOLID_ITEM_GROUPS.get(featureGroupIndex);
    }

    public static void setStrictlyOrdered(boolean strictlyOrdered) {
        currentStrictlyOrdered = strictlyOrdered;
    }

    public static boolean strictlyOrdered() {
        return currentStrictlyOrdered;
    }

    public static void endFrame() {
        SOLID_ITEM_GROUPS.clear();
        currentStrictlyOrdered = true;
        phaseContextValid = false;
    }
}
