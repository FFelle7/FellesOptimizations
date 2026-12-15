package dev.felle.optimizations.culling;

import dev.felle.optimizations.compat.IrisCompat;
import dev.felle.optimizations.core.Features;
import dev.felle.optimizations.compat.FakeHaxCompat;
import dev.felle.optimizations.visibility.Visibility;
import dev.felle.optimizations.visibility.VisibilityService.ConsumerKey;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;

/** Original extract-stage culling, shared by vanilla and Sodium's per-frame dispatcher calls. */
public final class BlockEntityCulling {
    // No render-bounds API exists in 26.3. Keep unknown/replaced renderers and renderers with unbounded contents.
    // These vanilla models fit inside the block plus a full block on every side, including animated lids/text.
    private static final Set<String> BOUNDED_RENDERERS = Set.of(
        "net.minecraft.client.renderer.blockentity.ChestRenderer",
        "net.minecraft.client.renderer.blockentity.StandingSignRenderer",
        "net.minecraft.client.renderer.blockentity.HangingSignRenderer",
        "net.minecraft.client.renderer.blockentity.ShulkerBoxRenderer",
        "net.minecraft.client.renderer.blockentity.BellRenderer",
        "net.minecraft.client.renderer.blockentity.BannerRenderer",
        "net.minecraft.client.renderer.blockentity.DecoratedPotRenderer",
        "net.minecraft.client.renderer.blockentity.EnchantTableRenderer"
    );
    // Owned by the render thread. A frame admitted with no geometry is distinct from a skipped frame.
    public static long attemptedFrames, admittedFrames, inhibitedFrames, alternatePasses;
    private static boolean inFrame;
    private static double camX, camY, camZ;
    private static long frameMillis;
    private static int tested, culled, kept;
    private static volatile int lastTested, lastCulled, lastKept;
    private static LongOpenHashSet culledPositions = new LongOpenHashSet();
    private static LongOpenHashSet lastCulledPositions = new LongOpenHashSet();
    public static volatile boolean trackTested;
    private static LongOpenHashSet testedPositions = new LongOpenHashSet();
    private static LongOpenHashSet lastTestedPositions = new LongOpenHashSet();
    public static final AtomicLong TOTAL_TESTED = new AtomicLong();
    public static final AtomicLong TOTAL_CULLED = new AtomicLong();

    private BlockEntityCulling() {}

    public static void beginFrame(Camera camera) {
        inFrame = false;
        if (!Features.BLOCK_ENTITY_CULLING.active()) return;
        try {
            attemptedFrames++;
            if (IrisCompat.alternateEntityPass()) { alternatePasses++; return; }
            tested = culled = kept = 0;
            culledPositions.clear();
            testedPositions.clear();
            if (FakeHaxCompat.cullingInhibited()) { inhibitedFrames++; return; }
            var level = Minecraft.getInstance().level;
            if (level == null || camera == null) return;
            Visibility.trackLevel(level);
            Visibility.ensureStarted();
            var position = camera.position();
            camX = position.x; camY = position.y; camZ = position.z;
            frameMillis = System.nanoTime() / 1_000_000L;
            Visibility.service().setCamera(camX, camY, camZ);
            inFrame = !level.getBlockState(BlockPos.containing(position)).isSolidRender();
            if (inFrame) admittedFrames++;
        } catch (Throwable t) {
            Features.BLOCK_ENTITY_CULLING.fail("beginFrame", t);
        }
    }

    public static boolean shouldCull(BlockEntityRenderDispatcher dispatcher, BlockEntity entity,
                                     ModelFeatureRenderer.CrumblingOverlay breaking, boolean global) {
        if (!inFrame || !Features.BLOCK_ENTITY_CULLING.active()) return false;
        try {
            tested++;
            BlockPos pos = entity.getBlockPos();
            if (trackTested) testedPositions.add(pos.asLong());
            var renderer = dispatcher.getRenderer(entity);
            var level = Minecraft.getInstance().level;
            if (global || breaking != null || renderer == null || renderer.shouldRenderOffScreen()
                || entity.getLevel() != level || !BOUNDED_RENDERERS.contains(renderer.getClass().getName())) {
                kept++;
                return false;
            }
            // Also honour breaking objects when another caller does not pass a crumbling overlay.
            var progress = level.destructionProgress().get(pos.asLong());
            if (progress != null && !progress.isEmpty()) { kept++; return false; }
            double minX = pos.getX() - 1.0, minY = pos.getY() - 1.0, minZ = pos.getZ() - 1.0;
            double maxX = pos.getX() + 2.0, maxY = pos.getY() + 2.0, maxZ = pos.getZ() + 2.0;
            double dx = Math.max(0, Math.max(minX - camX, camX - maxX));
            double dy = Math.max(0, Math.max(minY - camY, camY - maxY));
            double dz = Math.max(0, Math.max(minZ - camZ, camZ - maxZ));
            if (dx * dx + dy * dy + dz * dz <= 2.5 * 2.5) { kept++; return false; }
            if (!Visibility.service().hidden(ConsumerKey.BLOCK_ENTITY, pos.asLong(), minX, minY, minZ, maxX, maxY, maxZ, frameMillis)) return false;
            culled++;
            culledPositions.add(pos.asLong());
            return true;
        } catch (Throwable t) {
            Features.BLOCK_ENTITY_CULLING.fail("shouldCull", t);
            return false;
        }
    }

    public static void endFrame() {
        try {
            if (!inFrame) {
                lastTested = lastCulled = lastKept = 0;
                lastCulledPositions.clear();
                lastTestedPositions.clear();
                return;
            }
            inFrame = false;
            LongOpenHashSet swap = lastCulledPositions;
            lastCulledPositions = culledPositions;
            culledPositions = swap;
            swap = lastTestedPositions;
            lastTestedPositions = testedPositions;
            testedPositions = swap;
            lastTested = tested; lastCulled = culled; lastKept = kept;
            TOTAL_TESTED.addAndGet(tested);
            TOTAL_CULLED.addAndGet(culled);
        } catch (Throwable t) {
            Features.BLOCK_ENTITY_CULLING.fail("endFrame", t);
        }
    }

    public static int lastFrameTested() { return lastTested; }
    public static int lastFrameCulled() { return lastCulled; }
    public static int lastFrameKeptByRule() { return lastKept; }
    public static boolean wasCulledLastFrame(BlockPos pos) { return lastCulledPositions.contains(pos.asLong()); }
    public static boolean wasTestedLastFrame(BlockPos pos) { return lastTestedPositions.contains(pos.asLong()); }
}
