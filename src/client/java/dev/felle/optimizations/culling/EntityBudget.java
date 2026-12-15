package dev.felle.optimizations.culling;

import dev.felle.optimizations.api.FellesOptApi;
import dev.felle.optimizations.core.Features;
import dev.felle.optimizations.core.Setting;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Leashable;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.boss.wither.WitherBoss;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;

/**
 * Draws only the nearest {@code entity_budget} entities that are in view (VISUAL tier, off by default). Players,
 * the camera entity and its vehicle, bosses, leashed and glowing entities, and API-exempt entities always draw and
 * do not use up the budget.
 */
public final class EntityBudget {
    public static final AtomicLong TOTAL_CULLED = new AtomicLong();
    private static double[] distances = new double[256];
    private static boolean inFrame;
    private static double camX, camY, camZ, limitSq;
    private static Entity cameraEntity, cameraRoot;
    private static int frameCulled;
    private static volatile int lastCulled, lastCandidates;
    /** Debug only (smoke test): ids hidden by the budget in the last finished frame. */
    private static IntOpenHashSet culledIds = new IntOpenHashSet(), lastCulledIds = new IntOpenHashSet();

    private EntityBudget() {}

    /** Start of {@code extractVisibleEntities}: finds the distance of the last entity that still fits. */
    public static void beginFrame(Camera camera, Frustum frustum) {
        inFrame = false;
        frameCulled = 0;
        culledIds.clear();
        if (!Features.ENTITY_BUDGET.active()) return;
        try {
            var level = Minecraft.getInstance().level;
            if (level == null || camera == null) return;
            Vec3 pos = camera.position();
            camX = pos.x; camY = pos.y; camZ = pos.z;
            cameraEntity = camera.entity();
            cameraRoot = cameraEntity == null ? null : cameraEntity.getRootVehicle();
            int n = 0;
            for (Entity e : level.entitiesForRendering()) {
                if (exempt(e) || !frustum.isVisible(e.getBoundingBox())) continue;
                if (n == distances.length) distances = java.util.Arrays.copyOf(distances, n * 2);
                distances[n++] = e.distanceToSqr(camX, camY, camZ);
            }
            lastCandidates = n;
            limitSq = BudgetSelect.kthSmallest(distances, n, Setting.ENTITY_BUDGET.get());
            inFrame = limitSq != Double.POSITIVE_INFINITY;
        } catch (Throwable t) {
            cameraEntity = null;
            cameraRoot = null;
            Features.ENTITY_BUDGET.fail("beginFrame", t);
        }
    }

    /** True when an entity vanilla would draw is beyond the budget. */
    public static boolean overBudget(Entity entity) {
        if (!inFrame) return false;
        try {
            if (entity.distanceToSqr(camX, camY, camZ) <= limitSq || exempt(entity)) return false;
            frameCulled++;
            culledIds.add(entity.getId());
            return true;
        } catch (Throwable t) {
            inFrame = false;
            Features.ENTITY_BUDGET.fail("overBudget", t);
            return false;
        }
    }

    public static void endFrame() {
        inFrame = false;
        cameraEntity = null;
        cameraRoot = null;
        lastCulled = frameCulled;
        TOTAL_CULLED.addAndGet(frameCulled);
        IntOpenHashSet swap = lastCulledIds;
        lastCulledIds = culledIds;
        culledIds = swap;
    }

    public static void resetLevel() {
        inFrame = false;
        cameraEntity = null;
        cameraRoot = null;
        culledIds.clear();
        lastCulledIds.clear();
        if (distances.length > 1024) distances = new double[256];
    }

    private static boolean exempt(Entity e) {
        if (e instanceof Player || e == cameraEntity || (cameraRoot != null && e.getRootVehicle() == cameraRoot)) return true;
        if (e instanceof EnderDragon || e instanceof WitherBoss) return true;
        if (e instanceof Leashable leashable && leashable.getLeashHolder() != null) return true;
        if (Minecraft.getInstance().shouldEntityAppearGlowing(e)) return true;
        return FellesOptApi.isCullExempt(e);
    }

    public static int lastFrameCulled() { return lastCulled; }
    public static int lastFrameCandidates() { return lastCandidates; }
    public static boolean wasCulledLastFrame(int id) { return lastCulledIds.contains(id); }
}
