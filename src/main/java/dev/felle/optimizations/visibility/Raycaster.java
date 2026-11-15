package dev.felle.optimizations.visibility;

/**
 * Voxel ray marching (Amanatides and Woo) through an {@link OcclusionVolume}.
 *
 * <p>The block holding the start point and the block holding the end point are never tested, so a camera inside a
 * block or an entity partly inside a wall still counts as seen when the line between them is open.
 */
public final class Raycaster {
    /** Rays longer than this many blocks are not traced: the target counts as visible. */
    public static final double MAX_DISTANCE = 512.0;

    private Raycaster() {}

    /** True when no solid block lies strictly between the two points. */
    public static boolean clear(OcclusionVolume volume, double x0, double y0, double z0, double x1, double y1, double z1) {
        double dx = x1 - x0, dy = y1 - y0, dz = z1 - z0;
        double length = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (length < 1.0e-6 || length > MAX_DISTANCE) return true;

        int x = floor(x0), y = floor(y0), z = floor(z0);
        int endX = floor(x1), endY = floor(y1), endZ = floor(z1);

        int stepX = dx > 0 ? 1 : dx < 0 ? -1 : 0;
        int stepY = dy > 0 ? 1 : dy < 0 ? -1 : 0;
        int stepZ = dz > 0 ? 1 : dz < 0 ? -1 : 0;

        // Parametric distance (0..1 along the segment) to cross one block on each axis, and to the first boundary.
        double tDeltaX = stepX != 0 ? Math.abs(1.0 / dx) : Double.POSITIVE_INFINITY;
        double tDeltaY = stepY != 0 ? Math.abs(1.0 / dy) : Double.POSITIVE_INFINITY;
        double tDeltaZ = stepZ != 0 ? Math.abs(1.0 / dz) : Double.POSITIVE_INFINITY;
        double tMaxX = stepX > 0 ? (x + 1 - x0) * tDeltaX : stepX < 0 ? (x0 - x) * tDeltaX : Double.POSITIVE_INFINITY;
        double tMaxY = stepY > 0 ? (y + 1 - y0) * tDeltaY : stepY < 0 ? (y0 - y) * tDeltaY : Double.POSITIVE_INFINITY;
        double tMaxZ = stepZ > 0 ? (z + 1 - z0) * tDeltaZ : stepZ < 0 ? (z0 - z) * tDeltaZ : Double.POSITIVE_INFINITY;

        int maxSteps = Math.abs(endX - x) + Math.abs(endY - y) + Math.abs(endZ - z) + 1;
        for (int i = 0; i < maxSteps; i++) {
            if (tMaxX < tMaxY) {
                if (tMaxX < tMaxZ) { x += stepX; tMaxX += tDeltaX; }
                else { z += stepZ; tMaxZ += tDeltaZ; }
            } else {
                if (tMaxY < tMaxZ) { y += stepY; tMaxY += tDeltaY; }
                else { z += stepZ; tMaxZ += tDeltaZ; }
            }
            if (x == endX && y == endY && z == endZ) return true;
            if (volume.isSolid(x, y, z)) return false;
        }
        return true;
    }

    /**
     * True when any part of the box can be seen from the camera: the centre and the eight corners (pulled slightly
     * inwards) are tried in turn, and the first open line wins.
     */
    public static boolean boxVisible(OcclusionVolume volume, double camX, double camY, double camZ,
                                     double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        if (camX >= minX && camX <= maxX && camY >= minY && camY <= maxY && camZ >= minZ && camZ <= maxZ) return true;
        double cx = (minX + maxX) * 0.5, cy = (minY + maxY) * 0.5, cz = (minZ + maxZ) * 0.5;
        if (clear(volume, camX, camY, camZ, cx, cy, cz)) return true;
        double ex = Math.min(0.05, (maxX - minX) * 0.25), ey = Math.min(0.05, (maxY - minY) * 0.25), ez = Math.min(0.05, (maxZ - minZ) * 0.25);
        double x0 = minX + ex, x1 = maxX - ex, y0 = minY + ey, y1 = maxY - ey, z0 = minZ + ez, z1 = maxZ - ez;
        // Corners facing the camera first: they are the most likely to be seen.
        double nearX = camX < cx ? x0 : x1, farX = camX < cx ? x1 : x0;
        double nearY = camY < cy ? y0 : y1, farY = camY < cy ? y1 : y0;
        double nearZ = camZ < cz ? z0 : z1, farZ = camZ < cz ? z1 : z0;
        double[] xs = {nearX, farX}, ys = {nearY, farY}, zs = {nearZ, farZ};
        for (int order = 0; order < 8; order++) {
            // order bits sorted so that corners with more "near" coordinates come first
            int bits = CORNER_ORDER[order];
            if (clear(volume, camX, camY, camZ, xs[bits & 1], ys[(bits >> 1) & 1], zs[(bits >> 2) & 1])) return true;
        }
        return false;
    }

    private static final int[] CORNER_ORDER = {0, 1, 2, 4, 3, 5, 6, 7};

    private static int floor(double v) {
        int i = (int) v;
        return v < i ? i - 1 : i;
    }
}
