package dev.felle.optimizations.sim.worldgen;

/**
 * One instance per pinned 26.3 noise aquifer, only during one enclosing chunk fill.
 * The owner thread alone may call rank. The private location array is filled with
 * Long.MAX_VALUE at construction. Each element changes at most once, when the
 * original producer materializes the site. No cached tile contains a cold element.
 */
public final class AquiferRanks {
    public long hits, misses;

    private long[] owner;
    private int width, depth, height, plane, gridMinX, gridMinY, gridMinZ;
    private final int[] offsets = new int[12];
    private final Tile[] tiles = {new Tile(), new Tile(), new Tile(), new Tile()};
    private final int[] result = new int[8];

    public AquiferRanks() {}

    private boolean bind(long[] sites, int sizeX, int sizeZ, int minX, int minY, int minZ) {
        if (sites == null || sites.length > 65535 || sizeX < 2 || sizeZ < 2
                || sizeX > sites.length / sizeZ) return false;
        int stride = sizeX * sizeZ;
        if (sites.length % stride != 0 || sites.length / stride < 3) return false;
        width = sizeX;
        depth = sizeZ;
        plane = stride;
        height = sites.length / stride;
        gridMinX = minX;
        gridMinY = minY;
        gridMinZ = minZ;
        // Stock traversal is X outermost, then Y, then Z. The origin is at Y-1.
        for (int i = 0; i < 12; i++)
            offsets[i] = i / 6 + (i % 6 / 2) * plane + (i & 1) * width;
        owner = sites;
        return true;
    }

    private int[] miss() {
        misses++;
        return null;
    }

    /**
     * Grid minima are absolute grid coordinates. Query coordinates are block positions.
     * Null delegates the entire query to vanilla. On success, immediately consume
     * four squared distances followed by four absolute site indices. The next call
     * reuses this instance's result array.
     */
    public int[] rank(long[] sites, int sizeX, int sizeZ, int minX, int minY, int minZ,
                      int x, int y, int z) {
        if (x < -30000000 || x >= 30000000 || z < -30000000 || z >= 30000000
                || y < -2048 || y >= 2048) return miss();
        if (owner == null && !bind(sites, sizeX, sizeZ, minX, minY, minZ)) return miss();
        if (owner != sites || width != sizeX || depth != sizeZ
                || gridMinX != minX || gridMinY != minY || gridMinZ != minZ) return miss();

        int gridX = (x - 5) >> 4;
        int gridY = Math.floorDiv(y + 1, 12) - 1;
        int gridZ = (z - 5) >> 4;
        long gx = (long) gridX - minX, gy = (long) gridY - minY, gz = (long) gridZ - minZ;
        if (gx < 0 || gx >= width - 1 || gz < 0 || gz >= depth - 1
                || gy < 0 || gy >= height - 2) return miss();
        int base = (int) (gx + gz * width + gy * plane);
        Tile tile = tiles[(((int) gx & 1) << 1) | ((int) gz & 1)];
        if (tile.base != base && !tile.load(sites, offsets, base, gridX, gridY, gridZ)) return miss();
        if (tile.rowY != y || tile.rowZ != z) tile.row(y, z);
        nearest(tile.axes, x, base);
        hits++;
        return result;
    }

    private void nearest(int[] axes, int x, int base) {
        int a = Integer.MAX_VALUE, b = a, c = a, d = a;
        for (int i = 0; i < 12; i++) {
            int dx = axes[i] - x;
            // Later equal distances replace earlier sites, including at the fourth cutoff.
            int score = ((dx * dx + axes[i + 36]) << 4) | (12 - i);
            if (score >= d) continue;
            d = Math.max(c, score);
            int s = Math.min(c, score);
            c = Math.max(b, s);
            int t = Math.min(b, s);
            b = Math.max(a, t);
            a = Math.min(a, t);
        }
        result[0] = a >>> 4;
        result[1] = b >>> 4;
        result[2] = c >>> 4;
        result[3] = d >>> 4;
        result[4] = base + offsets[12 - (a & 15)];
        result[5] = base + offsets[12 - (b & 15)];
        result[6] = base + offsets[12 - (c & 15)];
        result[7] = base + offsets[12 - (d & 15)];
    }

    private static final class Tile {
        final int[] axes = new int[48];
        int base = -1;
        int rowY, rowZ;

        boolean load(long[] sites, int[] offsets, int index, int gx, int gy, int gz) {
            // A partial refill invalidates the old tile before any coordinate is overwritten.
            base = -1;
            rowY = Integer.MIN_VALUE;
            for (int i = 0; i < 12; i++) {
                long p = sites[index + offsets[i]];
                if (p == Long.MAX_VALUE) return false;
                // Signed 26/12/26 BlockPos fields and pinned 10/9/10 random bounds.
                int x = (int) (p >> 38);
                int y = (int) (p << 52 >> 52);
                int z = (int) (p << 26 >> 38);
                int ox = x - ((gx + i / 6) << 4);
                int oy = y - (gy + (i % 6) / 2) * 12;
                int oz = z - ((gz + (i & 1)) << 4);
                if (ox < 0 || ox >= 10 || oy < 0 || oy >= 9 || oz < 0 || oz >= 10) return false;
                axes[i] = x;
                axes[i + 12] = y;
                axes[i + 24] = z;
            }
            base = index;
            return true;
        }

        void row(int y, int z) {
            for (int i = 0; i < 12; i++) {
                int dy = axes[i + 12] - y, dz = axes[i + 24] - z;
                axes[i + 36] = dy * dy + dz * dz;
            }
            rowY = y;
            rowZ = z;
        }
    }
}
