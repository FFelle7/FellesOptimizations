package dev.felle.optimizations.visibility;

import dev.felle.optimizations.core.Features;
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
            SERVICE.clear();
        }
    }

    public static void onChunkLoad(ClientLevel level, LevelChunk chunk) {
        if (!Features.VISIBILITY.active()) return;
        try {
            trackLevel(level);
            int cx = chunk.getPos().x(), cz = chunk.getPos().z();
            LevelChunkSection[] sections = chunk.getSections();
            for (int i = 0; i < sections.length; i++) {
                int sy = chunk.getSectionYFromSectionIndex(i);
                LevelChunkSection section = sections[i];
                if (section == null || section.hasOnlyAir() || !section.maybeHas(BlockState::isSolidRender)) {
                    SERVICE.submit(v -> v.setSection(cx, sy, cz, null));
                    continue;
                }
                // Copy on the render thread; the worker reads only its private copy.
                PalettedContainer<BlockState> copy = section.getStates().copy();
                SERVICE.submit(v -> v.setSection(cx, sy, cz, solidBits(copy)));
            }
        } catch (Throwable t) {
            Features.VISIBILITY.fail("chunk load", t);
        }
    }

    public static void onChunkUnload(ClientLevel level, LevelChunk chunk) {
        if (!Features.VISIBILITY.active() || level != currentLevel) return;
        int cx = chunk.getPos().x(), cz = chunk.getPos().z();
        SERVICE.submit(v -> v.removeColumn(cx, cz));
    }

    public static void onBlockChanged(BlockPos pos, BlockState newState) {
        if (!Features.VISIBILITY.active()) return;
        try {
            int x = pos.getX(), y = pos.getY(), z = pos.getZ();
            boolean solid = newState.isSolidRender();
            SERVICE.submit(v -> v.setBlock(x, y, z, solid));
        } catch (Throwable t) {
            Features.VISIBILITY.fail("block change", t);
        }
    }

    public static void onDisconnect() {
        currentLevel = null;
        SERVICE.clear();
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
