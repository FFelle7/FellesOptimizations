package dev.felle.optimizations.sim;

import it.unimi.dsi.fastutil.longs.LongIterator;
import java.util.NoSuchElementException;
import net.minecraft.world.level.ChunkPos;

/** Streams an inclusive block rectangle in chunk order, with a bounded total number of positions. */
final class ChunkRectangle implements LongIterator {
    private static final long MAX_CHUNKS = 150_000;
    private static final int LIMIT = 30_000_000;
    private final int minX, maxX;
    private final int maxZ;
    private int x, z;
    final long total;

    ChunkRectangle(int minBlockX, int minBlockZ, int maxBlockX, int maxBlockZ) {
        if (minBlockX > maxBlockX || minBlockZ > maxBlockZ || minBlockX < -LIMIT || minBlockZ < -LIMIT
            || maxBlockX >= LIMIT || maxBlockZ >= LIMIT) throw new IllegalArgumentException("Invalid block rectangle.");
        x = minX = Math.floorDiv(minBlockX, 16);
        z = Math.floorDiv(minBlockZ, 16);
        maxX = Math.floorDiv(maxBlockX, 16);
        maxZ = Math.floorDiv(maxBlockZ, 16);
        total = (maxX - minX + 1L) * (maxZ - z + 1L);
        if (total > MAX_CHUNKS) throw new IllegalArgumentException("Rectangle exceeds " + MAX_CHUNKS + " chunks.");
    }

    @Override public boolean hasNext() { return z <= maxZ; }

    @Override public long nextLong() {
        if (!hasNext()) throw new NoSuchElementException();
        long position = ChunkPos.pack(x, z);
        if (x == maxX) {
            x = minX;
            z++;
        } else {
            x++;
        }
        return position;
    }
}
