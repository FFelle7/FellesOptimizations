package dev.felle.optimizations.culling;

import dev.felle.optimizations.core.Features;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.decoration.ArmorStand;

/**
 * Server holograms are invisible armour stands with a visible name. For those, vanilla's full submit draws nothing
 * but the name: the body is invisible, every equipment layer is empty, and invisible entities have no shadow. This
 * sends them down the existing name-tag-only path. Anything that would draw more keeps vanilla's path: teammates who
 * see invisible entities, fire, leashes, outlines, glowing, shadows or any equipment.
 */
public final class HologramFastPath {
    public static final AtomicLong APPLIED = new AtomicLong();
    /** Debug only (smoke test): ids that took the fast path since the last {@link #clearTracking()}. */
    public static volatile boolean track;
    private static final IntOpenHashSet SEEN = new IntOpenHashSet();

    private HologramFastPath() {}

    public static boolean applies(Entity entity, EntityRenderState state) {
        if (!Features.HOLOGRAM_FAST_PATH.active() || !(entity instanceof ArmorStand stand)) return false;
        try {
            if (!state.isInvisible || state.displayFireAnimation || state.leashStates != null || state.outlineColor != 0
                || !state.shadowPieces.isEmpty()) return false;
            Minecraft mc = Minecraft.getInstance();
            if (mc.player == null || !stand.isInvisibleTo(mc.player) || mc.shouldEntityAppearGlowing(stand)) return false;
            for (EquipmentSlot slot : EquipmentSlot.VALUES) {
                if (!stand.getItemBySlot(slot).isEmpty()) return false;
            }
            APPLIED.incrementAndGet();
            if (track) SEEN.add(entity.getId());
            return true;
        } catch (Throwable t) {
            Features.HOLOGRAM_FAST_PATH.fail("hologram check", t);
            return false;
        }
    }

    public static boolean seen(int entityId) { return SEEN.contains(entityId); }

    public static void clearTracking() { SEEN.clear(); }
}
