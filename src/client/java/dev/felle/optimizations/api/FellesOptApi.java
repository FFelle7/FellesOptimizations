package dev.felle.optimizations.api;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;

/**
 * Public API for sibling mods (FellesVisuals, FakeHax and others).
 *
 * <p>Call from the render thread or during client init. Every method returns a handle; call {@link Runnable#run()}
 * on it to undo the registration.
 */
public final class FellesOptApi {
    private static final List<Predicate<? super Entity>> CULL_EXEMPTIONS = new CopyOnWriteArrayList<>();
    private static final List<BooleanSupplier> THROTTLE_INHIBITORS = new CopyOnWriteArrayList<>();

    private FellesOptApi() {}

    /** Entities matching {@code predicate} are never hidden by occlusion culling. */
    public static Runnable exemptFromCulling(Predicate<? super Entity> predicate) {
        CULL_EXEMPTIONS.add(predicate);
        return () -> CULL_EXEMPTIONS.remove(predicate);
    }

    /** Entities of this type are never hidden by occlusion culling. */
    public static Runnable exemptFromCulling(EntityType<?> type) {
        return exemptFromCulling(e -> e.getType() == type);
    }

    /**
     * While {@code active} returns true, the idle and unfocused frame-rate throttle (Phase 3) stays off; use this for
     * cinematics that must keep playing while the window is unfocused.
     */
    public static Runnable inhibitThrottle(BooleanSupplier active) {
        THROTTLE_INHIBITORS.add(active);
        return () -> THROTTLE_INHIBITORS.remove(active);
    }

    // ---- used by FellesOptimizations itself ----------------------------------------------------------------

    public static boolean isCullExempt(Entity entity) {
        for (Predicate<? super Entity> p : CULL_EXEMPTIONS) {
            try {
                if (p.test(entity)) return true;
            } catch (Throwable t) {
                return true; // a broken predicate must never hide anything
            }
        }
        return false;
    }

    public static boolean throttleInhibited() {
        for (BooleanSupplier s : THROTTLE_INHIBITORS) {
            try {
                if (s.getAsBoolean()) return true;
            } catch (Throwable t) {
                return true;
            }
        }
        return false;
    }

    public static int cullExemptionCount() { return CULL_EXEMPTIONS.size(); }

    public static int throttleInhibitorCount() { return THROTTLE_INHIBITORS.size(); }
}
