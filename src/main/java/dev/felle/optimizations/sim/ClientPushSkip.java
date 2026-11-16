package dev.felle.optimizations.sim;

import dev.felle.optimizations.core.Features;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.LivingEntity;

/**
 * On the client, {@code LivingEntity.pushEntities} scans every entity whose box overlaps the pusher, but vanilla's
 * {@code EntitySelector.pushableBy} then keeps only the local player (and the local player never finds itself).
 * So when the local player's box does not overlap the pusher's box, the scan's result is always empty: skipping it
 * changes nothing. In crowded mob farms that scan runs for every mob against every other mob, every tick.
 */
public final class ClientPushSkip {
    public static final AtomicLong SKIPPED = new AtomicLong();
    public static final AtomicLong KEPT = new AtomicLong();

    private ClientPushSkip() {}

    /** True when vanilla's push scan for {@code pusher} is guaranteed to find nothing. */
    public static boolean skip(LivingEntity pusher) {
        if (!Features.CLIENT_PUSH_SKIP.active()) return false;
        try {
            if (!pusher.level().isClientSide()) return false;
            LocalPlayer player = Minecraft.getInstance().player;
            // The local player's own scan excludes the local player, the only entity it could ever find.
            if (player == null || player == pusher || player.level() != pusher.level()
                || !player.getBoundingBox().intersects(pusher.getBoundingBox())) {
                SKIPPED.incrementAndGet();
                return true;
            }
            KEPT.incrementAndGet();
            return false;
        } catch (Throwable t) {
            Features.CLIENT_PUSH_SKIP.fail("push skip", t);
            return false;
        }
    }
}
