package dev.felle.optimizations.visibility;

import dev.felle.optimizations.core.Features;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import java.util.ArrayList;
import java.util.BitSet;
import net.minecraft.client.Minecraft;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;

/**
 * Minecraft side of the visibility service: feeds chunk loads, unloads and block changes into the worker's
 * occlusion volume, and starts the worker on first use. A full opaque cube is a block state whose
 * {@code isSolidRender()} is true; everything else (glass, leaves, slabs, fluids) lets rays through.
 */
public final class Visibility {
    private static final VisibilityService SERVICE = new VisibilityService(t -> Features.VISIBILITY.fail("visibility worker", t));
    private static ClientLevel currentLevel;
    private static final LongOpenHashSet LOADED = new LongOpenHashSet();
    private static final LongOpenHashSet SNAPSHOTTED = new LongOpenHashSet();
    private static final LongLinkedOpenHashSet RESNAPSHOT = new LongLinkedOpenHashSet();
    private static final int SNAPSHOT_RESERVATION = 32 * 1024;
    /** Covers Minecraft's max entity tracking range (10 chunks = 160 blocks) with zero false hides outside. */
    private static final int OCCLUSION_RADIUS = 10;
    private static final int EVICT_RADIUS = 12;
    private static int lastCamChunkX = Integer.MIN_VALUE, lastCamChunkZ = Integer.MIN_VALUE;
    private static boolean capturing;
    private static boolean overflow;

    private Visibility() {}

    public static VisibilityService service() { return SERVICE; }

    /** Starts the worker if the feature is active. Render thread. */
    public static void ensureStarted() {
        if (Features.VISIBILITY.active() && !SERVICE.running()) SERVICE.start();
    }

    /** Called every frame and on chunk events: a new level wipes everything known about the old one. */
    public static void trackLevel(ClientLevel level) {
        if (level != currentLevel) {
            currentLevel = level;
            LOADED.clear();
            SNAPSHOTTED.clear();
            RESNAPSHOT.clear();
            lastCamChunkX = Integer.MIN_VALUE;
            lastCamChunkZ = Integer.MIN_VALUE;
            capturing = false;
            overflow = false;
            SERVICE.clear();
        }
    }

    public static void onChunkLoad(ClientLevel level, LevelChunk chunk) {
        if (!Features.VISIBILITY.active()) return;
        try {
            if (currentLevel == null) trackLevel(level);
            if (currentLevel != level) return;
            long packed = chunk.getPos().pack();
            LOADED.add(packed);
            if (!capturing || overflow) return;
            RESNAPSHOT.remove(packed);
            if (!inRadius(chunk.getPos().x(), chunk.getPos().z(), OCCLUSION_RADIUS)) {
                // A replacement may have arrived in the eviction margin before the old column unloaded.
                forgetColumn(level, chunk);
                return;
            }
            snapshot(chunk);
        } catch (Throwable t) {
            Features.VISIBILITY.fail("chunk load", t);
        }
    }

    private static void snapshot(LevelChunk chunk) {
        int cx = chunk.getPos().x(), cz = chunk.getPos().z();
        LevelChunkSection[] sections = chunk.getSections();
        if (sections.length == 0) {
            SNAPSHOTTED.add(chunk.getPos().pack());
            return;
        }
        // Capture the entire column before publishing it. Only private palette copies
        // and uniform flags cross to the worker, never the chunk or its sections.
        var mixed = new ArrayList<PalettedContainer<BlockState>>(sections.length);
        var solid = new BitSet(sections.length);
        int[] sectionY = new int[sections.length];
        long reservation = 0;
        for (int i = 0; i < sections.length; i++) {
            sectionY[i] = chunk.getSectionYFromSectionIndex(i);
            LevelChunkSection section = sections[i];
            if (section == null || section.hasOnlyAir() || !section.maybeHas(BlockState::isSolidRender)) {
                mixed.add(null);
            } else if (!section.maybeHas(state -> !state.isSolidRender())) {
                solid.set(i);
                mixed.add(null);
            } else {
                mixed.add(section.getStates().copy());
                reservation += SNAPSHOT_RESERVATION;
            }
        }
        overflow |= !SERVICE.submitColumn(sections.length, reservation, (volume, i) -> {
            PalettedContainer<BlockState> copy = mixed.get(i);
            long[] bits = copy != null ? solidBits(copy) : solid.get(i) ? OcclusionVolume.ALL_SOLID : null;
            volume.setSection(cx, sectionY[i], cz, bits);
        });
        if (!overflow) SNAPSHOTTED.add(chunk.getPos().pack());
    }

    private static boolean inRadius(int cx, int cz, int radius) {
        if (lastCamChunkX == Integer.MIN_VALUE) updateCameraChunk();
        if (lastCamChunkX == Integer.MIN_VALUE) return true;
        return Math.abs(cx - lastCamChunkX) <= radius && Math.abs(cz - lastCamChunkZ) <= radius;
    }

    private static boolean updateCameraChunk() {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.gameRenderer == null || mc.gameRenderer.mainCamera() == null) return false;
        var pos = mc.gameRenderer.mainCamera().position();
        int cx = ((int) Math.floor(pos.x)) >> 4;
        int cz = ((int) Math.floor(pos.z)) >> 4;
        if (cx == lastCamChunkX && cz == lastCamChunkZ) return false;
        lastCamChunkX = cx;
        lastCamChunkZ = cz;
        return true;
    }

    public static void onChunkUnload(ClientLevel level, LevelChunk chunk) {
        if (!Features.VISIBILITY.active() || level != currentLevel) return;
        LOADED.remove(chunk.getPos().pack());
        forgetColumn(level, chunk);
    }

    private static void forgetColumn(ClientLevel level, LevelChunk chunk) {
        int cx = chunk.getPos().x(), cz = chunk.getPos().z();
        long packed = chunk.getPos().pack();
        RESNAPSHOT.remove(packed);
        if (SNAPSHOTTED.remove(packed) && capturing && !overflow) {
            int minY = level.getMinSectionY(), maxY = level.getMaxSectionY();
            overflow |= !SERVICE.submit(v -> v.removeColumn(cx, cz, minY, maxY));
        }
    }

    public static void endExtraction() {
        if (!Features.VISIBILITY.active()) return;
        boolean needed = Features.ENTITY_CULLING.active() || Features.BLOCK_ENTITY_CULLING.active() || Features.PARTICLE_CULLING.active();
        if (needed && dev.felle.optimizations.compat.FakeHaxCompat.cullingInhibited()) needed = false;
        if (!needed && capturing) {
            SERVICE.clear();
            SNAPSHOTTED.clear();
            RESNAPSHOT.clear();
            capturing = false;
            overflow = false;
        }
        if (!needed || currentLevel == null) return;
        boolean movedChunk = updateCameraChunk();
        if (!capturing || overflow) {
            capturing = true;
            overflow = false;
            SNAPSHOTTED.clear();
            RESNAPSHOT.clear();
            LongIterator it = LOADED.iterator();
            while (it.hasNext()) {
                long packed = it.nextLong();
                if (inRadius(ChunkPos.getX(packed), ChunkPos.getZ(packed), OCCLUSION_RADIUS)) {
                    RESNAPSHOT.add(packed);
                }
            }
        } else if (movedChunk) {
            // Rebuild pending work from the new radius. Old pending columns have no matching unload entry.
            RESNAPSHOT.clear();
            int minY = currentLevel.getMinSectionY(), maxY = currentLevel.getMaxSectionY();
            LongIterator sit = SNAPSHOTTED.iterator();
            while (sit.hasNext()) {
                long packed = sit.nextLong();
                int cx = ChunkPos.getX(packed), cz = ChunkPos.getZ(packed);
                if (!inRadius(cx, cz, EVICT_RADIUS)) {
                    sit.remove();
                    overflow |= !SERVICE.submit(v -> v.removeColumn(cx, cz, minY, maxY));
                }
            }
            LongIterator lit = LOADED.iterator();
            while (lit.hasNext()) {
                long packed = lit.nextLong();
                if (!SNAPSHOTTED.contains(packed) && inRadius(ChunkPos.getX(packed), ChunkPos.getZ(packed), OCCLUSION_RADIUS)) {
                    RESNAPSHOT.add(packed);
                }
            }
        }
        try {
            for (int remaining = 4; remaining > 0 && !RESNAPSHOT.isEmpty() && !overflow; remaining--) {
                ChunkPos pos = ChunkPos.unpack(RESNAPSHOT.removeFirstLong());
                LevelChunk chunk = currentLevel.getChunkSource().getChunk(pos.x(), pos.z(), false);
                if (chunk == null) continue;
                if (!SERVICE.hasSnapshotCapacity(chunk.getSections().length, SNAPSHOT_RESERVATION)) {
                    RESNAPSHOT.addAndMoveToFirst(pos.pack());
                    break;
                }
                snapshot(chunk);
            }
            SERVICE.endFrame(System.nanoTime() / 1_000_000L);
        } catch (Throwable t) {
            Features.VISIBILITY.fail("extraction publication", t);
        }
    }

    public static void onBlockChanged(ClientLevel level, BlockPos pos, BlockState oldState, BlockState newState) {
        if (!Features.VISIBILITY.active() || !capturing || overflow) return;
        try {
            int x = pos.getX(), y = pos.getY(), z = pos.getZ();
            overflow |= !submitBlockChange(SERVICE, level, currentLevel, SNAPSHOTTED,
                x, y, z, oldState.isSolidRender(), newState.isSolidRender());
        } catch (Throwable t) {
            Features.VISIBILITY.fail("block change", t);
        }
    }

    static boolean submitBlockChange(VisibilityService service, Object source, Object current,
                                     LongOpenHashSet captured, int x, int y, int z, boolean old, boolean solid) {
        // The next snapshot captures pending columns. An untracked edit would survive their unload.
        if (old == solid || current == null || source != current || !captured.contains(ChunkPos.pack(x >> 4, z >> 4)))
            return true;
        return service.submit(v -> v.setBlock(x, y, z, solid));
    }

    public static void onDisconnect() {
        trackLevel(null);
    }

    static long[] solidBits(PalettedContainer<BlockState> states) {
        long[] bits = new long[OcclusionVolume.WORDS];
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    if (states.get(x, y, z).isSolidRender()) {
                        int i = OcclusionVolume.index(x, y, z);
                        bits[i >>> 6] |= 1L << (i & 63);
                    }
                }
            }
        }
        return bits;
    }
}
