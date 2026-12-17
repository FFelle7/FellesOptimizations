package dev.felle.optimizations.culling;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.felle.optimizations.compat.IrisCompat;
import dev.felle.optimizations.api.FellesOptApi;
import dev.felle.optimizations.core.Features;
import dev.felle.optimizations.compat.FakeHaxCompat;
import dev.felle.optimizations.mixin.culling.entity.EntityRendererInvoker;
import dev.felle.optimizations.visibility.Visibility;
import dev.felle.optimizations.visibility.VisibilityService;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Leashable;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.boss.wither.WitherBoss;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Occlusion culling for entities, decided at {@code LevelExtractor.isEntityVisible} after vanilla's own frustum and
 * section checks. Uses the real camera position, so detached cameras (FreeLook, AFK films) work.
 */
public final class EntityCulling {
    public enum Decision { RENDER, CULL, NAME_TAG_ONLY }

    /** Entities whose box is larger than this in any direction are never culled. */
    static final double HUGE_BOX = 6.0;
    /** Entities this close to the camera are never culled. */
    static final double NEAR_DISTANCE = 2.5;
    /** Vanilla draws name tags up to 64 blocks away. */
    static final double NAME_TAG_DISTANCE = 64.0;
    private static final long KEY_SPACE = 1L << 60;

    // Per-frame state, render thread only.
    // Owned by the render thread. A frame admitted with no geometry is distinct from a skipped frame.
    public static long attemptedFrames, admittedFrames, inhibitedFrames, alternatePasses;
    private static boolean inFrame;
    private static double camX, camY, camZ;
    private static Entity cameraEntity;
    private static Entity cameraRoot;
    private static long frameMillis;
    private static IntOpenHashSet nameTagOnlyIds = new IntOpenHashSet();
    private static IntOpenHashSet culledIds = new IntOpenHashSet();
    private static IntOpenHashSet lastCulledIds = new IntOpenHashSet();
    private static final IntOpenHashSet lastNameTagOnlyIds = new IntOpenHashSet();
    /** Debug only (smoke test): remember which entities reached the occlusion test. */
    public static volatile boolean trackTested;
    private static final IntOpenHashSet testedIds = new IntOpenHashSet();
    private static final IntOpenHashSet lastTestedIds = new IntOpenHashSet();
    private static int frameTested, frameCulled, frameNameTags, frameKept;

    // Statistics.
    public static final AtomicLong TOTAL_TESTED = new AtomicLong();
    public static final AtomicLong TOTAL_CULLED = new AtomicLong();
    public static final AtomicLong TOTAL_NAME_TAG_ONLY = new AtomicLong();
    public static final AtomicLong TOTAL_KEPT_BY_RULE = new AtomicLong();
    public static final AtomicLong FRAMES_SKIPPED_CAMERA_IN_BLOCK = new AtomicLong();
    private static volatile int lastTested, lastCulled, lastNameTags, lastKept;

    private EntityCulling() {}

    // Entities actually extracted (drawn) per frame, for hidden_entity_ticks. Render thread only.
    private static IntOpenHashSet drawnIds = new IntOpenHashSet();
    private static IntOpenHashSet lastDrawnIds = new IntOpenHashSet();

    /** Called for every entity vanilla extracts this frame. */
    public static void recordDrawn(Entity entity) {
        if (Features.HIDDEN_ENTITY_TICKS.active()) drawnIds.add(entity.getId());
    }

    /** True when the entity was extracted for drawing in the last finished frame. */
    public static boolean wasDrawnLastFrame(int entityId) { return lastDrawnIds.contains(entityId); }

    /** Start of {@code extractVisibleEntities}. */
    public static void beginFrame(Camera camera) {
        IntOpenHashSet drawnSwap = lastDrawnIds;
        lastDrawnIds = drawnIds;
        drawnIds = drawnSwap;
        drawnIds.clear();
        inFrame = false;
        if (!Features.ENTITY_CULLING.active()) return;
        try {
            attemptedFrames++;
            if (IrisCompat.alternateEntityPass()) { alternatePasses++; return; }
            if (FakeHaxCompat.cullingInhibited()) { inhibitedFrames++; return; }
            Minecraft mc = Minecraft.getInstance();
            ClientLevel level = mc.level;
            if (level == null || camera == null) return;
            Visibility.trackLevel(level);
            Visibility.ensureStarted();
            Vec3 pos = camera.position();
            camX = pos.x;
            camY = pos.y;
            camZ = pos.z;
            cameraEntity = camera.entity();
            cameraRoot = cameraEntity == null ? null : cameraEntity.getRootVehicle();
            frameMillis = System.nanoTime() / 1_000_000L;
            Visibility.service().setCamera(camX, camY, camZ);
            nameTagOnlyIds.clear();
            culledIds.clear();
            frameTested = frameCulled = frameNameTags = frameKept = 0;
            // A camera inside an opaque block (spectator no-clip) would see every ray blocked: cull nothing.
            if (level.getBlockState(BlockPos.containing(camX, camY, camZ)).isSolidRender()) {
                FRAMES_SKIPPED_CAMERA_IN_BLOCK.incrementAndGet();
                return;
            }
            inFrame = true;
            if (inFrame) admittedFrames++;
        } catch (Throwable t) {
            cameraEntity = null;
            cameraRoot = null;
            Features.ENTITY_CULLING.fail("beginFrame", t);
        }
    }

    /** Release world/entity references on disconnect or level change. */
    public static void resetLevel() {
        inFrame = false;
        cameraEntity = null;
        cameraRoot = null;
        nameTagOnlyIds.clear();
        culledIds.clear();
        lastCulledIds.clear();
        lastNameTagOnlyIds.clear();
        testedIds.clear();
        lastTestedIds.clear();
        drawnIds.clear();
        lastDrawnIds.clear();
    }

    /** End of {@code extractVisibleEntities}. */
    public static void endFrame() {
        cameraEntity = null;
        cameraRoot = null;
        if (!inFrame) {
            lastTested = lastCulled = lastNameTags = lastKept = 0;
            lastCulledIds.clear();
            lastNameTagOnlyIds.clear();
            lastTestedIds.clear();
            testedIds.clear();
            return;
        }
        inFrame = false;
        try {
            IntOpenHashSet swap = lastCulledIds;
            lastCulledIds = culledIds;
            culledIds = swap;
            lastNameTagOnlyIds.clear();
            lastNameTagOnlyIds.addAll(nameTagOnlyIds);
            if (trackTested) {
                lastTestedIds.clear();
                lastTestedIds.addAll(testedIds);
                testedIds.clear();
            }
            lastTested = frameTested;
            lastCulled = frameCulled;
            lastNameTags = frameNameTags;
            lastKept = frameKept;
            TOTAL_TESTED.addAndGet(frameTested);
            TOTAL_CULLED.addAndGet(frameCulled);
            TOTAL_NAME_TAG_ONLY.addAndGet(frameNameTags);
            TOTAL_KEPT_BY_RULE.addAndGet(frameKept);
        } catch (Throwable t) {
            Features.ENTITY_CULLING.fail("endFrame", t);
        }
    }

    /** Called for each entity vanilla already considers visible. */
    public static Decision decide(Entity entity) {
        if (!inFrame || !Features.ENTITY_CULLING.active()) return Decision.RENDER;
        try {
            frameTested++;
            if (trackTested) testedIds.add(entity.getId());
            if (neverCull(entity)) {
                frameKept++;
                return Decision.RENDER;
            }
            AABB box = entity.getBoundingBox();
            // Cover the interpolated position between last tick and this one.
            double ox = entity.xOld - entity.getX(), oy = entity.yOld - entity.getY(), oz = entity.zOld - entity.getZ();
            double minX = Math.min(box.minX, box.minX + ox) - 0.25, maxX = Math.max(box.maxX, box.maxX + ox) + 0.25;
            double minY = Math.min(box.minY, box.minY + oy) - 0.25, maxY = Math.max(box.maxY, box.maxY + oy) + 0.25;
            double minZ = Math.min(box.minZ, box.minZ + oz) - 0.25, maxZ = Math.max(box.maxZ, box.maxZ + oz) + 0.25;
            if (distanceSqToBox(minX, minY, minZ, maxX, maxY, maxZ) < NEAR_DISTANCE * NEAR_DISTANCE) {
                frameKept++;
                return Decision.RENDER;
            }
            VisibilityService service = Visibility.service();
            if (!service.hidden(KEY_SPACE | (entity.getId() & 0xFFFFFFFFL), minX, minY, minZ, maxX, maxY, maxZ, frameMillis)) {
                return Decision.RENDER;
            }
            if (showsNameTagThroughWalls(entity)) {
                frameNameTags++;
                nameTagOnlyIds.add(entity.getId());
                return Decision.NAME_TAG_ONLY;
            }
            frameCulled++;
            culledIds.add(entity.getId());
            return Decision.CULL;
        } catch (Throwable t) {
            Features.ENTITY_CULLING.fail("decide", t);
            return Decision.RENDER;
        }
    }

    /** True when the render state extracted for this entity should draw only its name tag. */
    public static boolean nameTagOnly(Entity entity) {
        return inFrame && !nameTagOnlyIds.isEmpty() && nameTagOnlyIds.contains(entity.getId());
    }

    /** Restore the caller's pose before the dispatcher falls back to a normal submit. */
    public static void submitNameOnly(EntityRendererInvoker renderer, EntityRenderState state, PoseStack poses,
                                      SubmitNodeCollector collector, CameraRenderState camera, double x, double y, double z) {
        PoseStack.Pose parent = poses.last();
        poses.pushPose();
        boolean submitted = false;
        try {
            poses.translate(x, y, z);
            renderer.fellesopt$submitNameDisplay(state, poses, collector, camera);
            submitted = true;
        } finally {
            if (submitted || poses.getClass() != PoseStack.class) {
                poses.popPose();
            } else {
                // Vanilla pushes again around score and name submission. A collector can throw
                // before that inner pop, leaving both pushes above the dispatcher's pose.
                while (poses.last() != parent && !poses.isEmpty()) poses.popPose();
            }
        }
    }

    static boolean neverCull(Entity entity) {
        if (entity == cameraEntity) return true;
        if (cameraRoot != null && entity.getRootVehicle() == cameraRoot) return true;
        if (entity instanceof EnderDragon || entity instanceof WitherBoss) return true;
        AABB box = entity.getBoundingBox();
        if (box.getXsize() > HUGE_BOX || box.getYsize() > HUGE_BOX || box.getZsize() > HUGE_BOX) return true;
        if (drawnBeyondBox(entity, box)) return true;
        if (entity instanceof Leashable leashable && leashable.getLeashHolder() != null) return true;
        if (Minecraft.getInstance().shouldEntityAppearGlowing(entity)) return true;
        return FellesOptApi.isCullExempt(entity);
    }

    /**
     * Entities whose model is not bounded by their physics box. A server's custom models (chests, furniture, signs) are
     * display entities, which a transformation can draw anywhere and which vanilla culls by a box of their own or not
     * at all, and marker armor stands, which have no box. Vanilla also treats a box of size zero as unknown.
     */
    static boolean drawnBeyondBox(Entity entity, AABB box) {
        return entity instanceof Display || entity instanceof ArmorStand stand && stand.isMarker() || degenerateBox(box);
    }

    static boolean degenerateBox(AABB box) {
        return box.getSize() < 1.0e-3;
    }

    /**
     * Vanilla draws a see-through name tag for players and for entities with a visible custom name, unless they are
     * sneaking. Those keep a name-tag-only render state.
     */
    static boolean showsNameTagThroughWalls(Entity entity) {
        if (entity.isDiscrete()) return false;
        if (!(entity instanceof Player) && !entity.shouldShowName()) return false;
        double dx = entity.getX() - camX, dy = entity.getY() - camY, dz = entity.getZ() - camZ;
        return dx * dx + dy * dy + dz * dz < NAME_TAG_DISTANCE * NAME_TAG_DISTANCE;
    }

    private static double distanceSqToBox(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        double dx = Math.max(0, Math.max(minX - camX, camX - maxX));
        double dy = Math.max(0, Math.max(minY - camY, camY - maxY));
        double dz = Math.max(0, Math.max(minZ - camZ, camZ - maxZ));
        return dx * dx + dy * dy + dz * dz;
    }

    // ---- statistics --------------------------------------------------------------------------------------

    public static int lastFrameTested() { return lastTested; }

    public static int lastFrameCulled() { return lastCulled; }

    public static int lastFrameNameTagOnly() { return lastNameTags; }

    public static int lastFrameKeptByRule() { return lastKept; }

    /** Ids culled in the last finished frame (render thread only; for the smoke test and debugging). */
    public static boolean wasCulledLastFrame(int entityId) { return lastCulledIds.contains(entityId); }

    /** Ids drawn as name tag only in the last finished frame (render thread only). */
    public static boolean wasNameTagOnlyLastFrame(int entityId) { return lastNameTagOnlyIds.contains(entityId); }

    /** With {@link #trackTested} on: ids vanilla passed to the occlusion test in the last finished frame. */
    public static boolean wasTestedLastFrame(int entityId) { return lastTestedIds.contains(entityId); }
}
