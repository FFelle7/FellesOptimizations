package dev.felle.optimizations.sim;

import dev.felle.optimizations.core.Features;
import dev.felle.optimizations.core.Setting;
import dev.felle.optimizations.culling.EntityCulling;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.RemotePlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;

/**
 * Mobs (and, with {@code hidden_entity_tick_players} = 1, other players) that were not drawn in the last frame, because
 * they were behind a wall or outside the view, and that are at least {@code hidden_entity_tick_distance} blocks from the camera,
 * run their client {@code tick()} only every {@code hidden_entity_tick_interval} ticks (VISUAL tier).
 * Vanilla's {@code commonTick()} still runs every tick, so their position and interpolation stay exact; only
 * client-side animation, particles and similar effects of hidden mobs slow down.
 */
public final class HiddenEntityTicks {
    public static final AtomicLong SKIPPED = new AtomicLong();
    public static final AtomicLong RUN = new AtomicLong();
    /** Debug only (smoke test): ids whose tick was skipped since the last {@link #clearTracking()}. */
    public static volatile boolean track;
    private static final IntOpenHashSet SKIPPED_IDS = new IntOpenHashSet();

    private HiddenEntityTicks() {}

    public static boolean skipTick(Entity entity) {
        if (!Features.HIDDEN_ENTITY_TICKS.active()) return false;
        try {
            if (!(entity instanceof LivingEntity) || !entity.level().isClientSide()) return false;
            if (entity instanceof Player && (!(entity instanceof RemotePlayer) || Setting.HIDDEN_TICK_PLAYERS.get() == 0)) return false;
            // Anything not drawn last frame: behind a wall, outside the view, or past the entity budget.
            if (EntityCulling.wasDrawnLastFrame(entity.getId())) return false;
            Minecraft mc = Minecraft.getInstance();
            Entity camera = mc.getCameraEntity();
            if (camera != null && entity.getRootVehicle() == camera.getRootVehicle()) return false;
            Vec3 cam = mc.gameRenderer.mainCamera().position();
            double min = Setting.HIDDEN_TICK_DISTANCE.get();
            if (entity.distanceToSqr(cam) < min * min) return false;
            if (shouldRun(ClientTicks.now(), entity.getId(), Setting.HIDDEN_TICK_INTERVAL.get())) {
                RUN.incrementAndGet();
                return false;
            }
            SKIPPED.incrementAndGet();
            if (track) SKIPPED_IDS.add(entity.getId());
            return true;
        } catch (Throwable t) {
            Features.HIDDEN_ENTITY_TICKS.fail("hidden tick", t);
            return false;
        }
    }

    /** Spreads throttled mobs over the interval so they do not all tick on the same client tick. */
    public static boolean shouldRun(int tick, int entityId, int interval) {
        return Math.floorMod(tick + entityId, interval) == 0;
    }

    public static boolean wasSkipped(int id) { return SKIPPED_IDS.contains(id); }

    public static void clearTracking() { SKIPPED_IDS.clear(); }
}
