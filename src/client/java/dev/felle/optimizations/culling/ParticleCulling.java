package dev.felle.optimizations.culling;

import dev.felle.optimizations.compat.IrisCompat;
import dev.felle.optimizations.compat.FakeHaxCompat;
import dev.felle.optimizations.core.Features;
import dev.felle.optimizations.visibility.Visibility;
import dev.felle.optimizations.visibility.VisibilityService.ConsumerKey;
import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;

/**
 * Occlusion culling for particles, decided next to vanilla's per-particle frustum test. Casting a ray per particle
 * would cost more than drawing it, so visibility is asked per block: every particle in a block shares that block's
 * answer (block box widened by a quarter block, like the entity test). Uses the shared visibility worker.
 */
public final class ParticleCulling {
    /** Blocks this close to the camera are never culled. */
    static final double NEAR_DISTANCE = 3.0;
    private static final byte UNKNOWN = 0, VISIBLE = 1, HIDDEN = 2;

    // Owned by the render thread. A frame admitted with no geometry is distinct from a skipped frame.
    public static long attemptedFrames, admittedFrames, inhibitedFrames, alternatePasses;
    private static boolean inFrame;
    private static double camX, camY, camZ;
    private static long frameMillis;
    private static final Long2ByteOpenHashMap frameCells = new Long2ByteOpenHashMap();
    private static int tested, culled;
    private static volatile int lastTested, lastCulled, lastCells;
    public static final AtomicLong TOTAL_TESTED = new AtomicLong();
    public static final AtomicLong TOTAL_CULLED = new AtomicLong();
    /** Debug only (smoke test): blocks whose particles were culled in the last finished frame. */
    public static volatile boolean trackCells;
    private static LongOpenHashSet culledCells = new LongOpenHashSet();
    private static LongOpenHashSet lastCulledCells = new LongOpenHashSet();

    private ParticleCulling() {}

    /** Start of {@code ParticleEngine.extract}. */
    public static void beginFrame(Camera camera) {
        inFrame = false;
        if (!Features.PARTICLE_CULLING.active()) return;
        try {
            attemptedFrames++;
            if (IrisCompat.alternateEntityPass()) { alternatePasses++; return; }
            tested = culled = 0;
            frameCells.clear();
            culledCells.clear();
            if (FakeHaxCompat.cullingInhibited()) { inhibitedFrames++; return; }
            var level = Minecraft.getInstance().level;
            if (level == null || camera == null) return;
            Visibility.trackLevel(level);
            Visibility.ensureStarted();
            var pos = camera.position();
            camX = pos.x; camY = pos.y; camZ = pos.z;
            frameMillis = System.nanoTime() / 1_000_000L;
            Visibility.service().setCamera(camX, camY, camZ);
            inFrame = !level.getBlockState(BlockPos.containing(pos)).isSolidRender();
            if (inFrame) admittedFrames++;
        } catch (Throwable t) {
            Features.PARTICLE_CULLING.fail("beginFrame", t);
        }
    }

    public static boolean inFrame() { return inFrame; }

    /** True when a particle at this position, already inside the frustum, may be skipped. */
    public static boolean hidden(double x, double y, double z) {
        if (!inFrame) return false;
        try {
            tested++;
            int bx = Mth.floor(x), by = Mth.floor(y), bz = Mth.floor(z);
            long key = BlockPos.asLong(bx, by, bz);
            byte known = frameCells.get(key);
            if (known == UNKNOWN) {
                known = decide(key, bx, by, bz) ? HIDDEN : VISIBLE;
                frameCells.put(key, known);
            }
            if (known == HIDDEN) {
                culled++;
                return true;
            }
            return false;
        } catch (Throwable t) {
            inFrame = false;
            Features.PARTICLE_CULLING.fail("hidden", t);
            return false;
        }
    }

    private static boolean decide(long key, int bx, int by, int bz) {
        double minX = bx - 0.25, minY = by - 0.25, minZ = bz - 0.25, maxX = bx + 1.25, maxY = by + 1.25, maxZ = bz + 1.25;
        double dx = Math.max(0, Math.max(minX - camX, camX - maxX));
        double dy = Math.max(0, Math.max(minY - camY, camY - maxY));
        double dz = Math.max(0, Math.max(minZ - camZ, camZ - maxZ));
        if (dx * dx + dy * dy + dz * dz < NEAR_DISTANCE * NEAR_DISTANCE) return false;
        boolean hidden = Visibility.service().hidden(ConsumerKey.PARTICLE, key, minX, minY, minZ, maxX, maxY, maxZ, frameMillis);
        if (hidden && trackCells) culledCells.add(key);
        return hidden;
    }

    /** End of {@code ParticleEngine.extract}. */
    public static void endFrame() {
        if (!inFrame) {
            lastTested = lastCulled = lastCells = 0;
            lastCulledCells.clear();
            return;
        }
        inFrame = false;
        try {
            lastTested = tested;
            lastCulled = culled;
            lastCells = frameCells.size();
            TOTAL_TESTED.addAndGet(tested);
            TOTAL_CULLED.addAndGet(culled);
            LongOpenHashSet swap = lastCulledCells;
            lastCulledCells = culledCells;
            culledCells = swap;
        } catch (Throwable t) {
            Features.PARTICLE_CULLING.fail("endFrame", t);
        }
    }

    public static int lastFrameTested() { return lastTested; }
    public static int lastFrameCulled() { return lastCulled; }
    public static int lastFrameCells() { return lastCells; }

    /** With {@link #trackCells} on: whether particles in this block were culled in the last finished frame. */
    public static boolean wasCellCulledLastFrame(int x, int y, int z) { return lastCulledCells.contains(BlockPos.asLong(x, y, z)); }
}
