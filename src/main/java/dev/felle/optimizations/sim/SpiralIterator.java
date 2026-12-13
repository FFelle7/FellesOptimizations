package dev.felle.optimizations.sim;

/**
 * Chunk offsets in a square spiral from the centre outwards: (0,0), then ring 1, ring 2 ... up to {@code radius}.
 * Covers exactly {@code (2r+1)^2} positions, each once. Pure logic.
 */
public final class SpiralIterator {
    private final int radius;
    private int ring, index, x, z;
    private long produced;

    public SpiralIterator(int radius) {
        this.radius = radius;
    }

    public static long total(int radius) { return (2L * radius + 1) * (2L * radius + 1); }

    public boolean hasNext() { return produced < total(radius); }

    public long produced() { return produced; }

    /** Next offset packed as {@code x} in the high and {@code z} in the low 32 bits. */
    public long next() {
        if (!hasNext()) throw new IllegalStateException("spiral finished");
        if (ring == 0) {
            produced++;
            ring = 1;
            index = 0;
            return pack(0, 0);
        }
        int side = 2 * ring;
        int edge = index / side, step = index % side;
        switch (edge) {
            case 0 -> { x = -ring + step; z = -ring; }
            case 1 -> { x = ring; z = -ring + step; }
            case 2 -> { x = ring - step; z = ring; }
            default -> { x = -ring; z = ring - step; }
        }
        if (++index >= 4 * side) {
            ring++;
            index = 0;
        }
        produced++;
        return pack(x, z);
    }

    public static long pack(int x, int z) { return ((long) x << 32) | (z & 0xFFFFFFFFL); }

    public static int unpackX(long packed) { return (int) (packed >> 32); }

    public static int unpackZ(long packed) { return (int) packed; }
}
