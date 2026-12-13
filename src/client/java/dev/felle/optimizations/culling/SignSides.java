package dev.felle.optimizations.culling;

/**
 * Which side of a sign board the camera cannot see. Pure geometry, no Minecraft classes.
 *
 * <p>The front of a sign with rotation {@code yRot} faces {@code (-sin yRot, 0, cos yRot)}, the same convention
 * vanilla uses in {@code SignBlockEntity.getSlotPlayerIsFacing}. Text sits just outside the board on each face. A side
 * is reported hidden only when the camera is clearly on the other side: at least {@link #MIN_DEPTH} blocks from the
 * board's centre plane and within {@link #MAX_ANGLE_DEGREES} of the board's normal. Inside that cone, every line of
 * sight to the far side's text passes through the opaque board, so dropping that text cannot change a pixel.
 */
public final class SignSides {
    public static final int NONE = 0, FRONT = 1, BACK = 2;
    public static final double MIN_DEPTH = 0.3;
    public static final double MAX_ANGLE_DEGREES = 60.0;
    private static final double MIN_COS = Math.cos(Math.toRadians(MAX_ANGLE_DEGREES));

    private SignSides() {}

    /**
     * @param dx camera minus board centre, in blocks
     * @return {@link #FRONT} or {@link #BACK} for the side that is certainly hidden, or {@link #NONE}
     */
    public static int hiddenSide(double dx, double dy, double dz, float yRotDegrees) {
        double rad = Math.toRadians(yRotDegrees);
        double nx = -Math.sin(rad), nz = Math.cos(rad);
        double along = dx * nx + dz * nz;
        double abs = Math.abs(along);
        if (abs < MIN_DEPTH) return NONE;
        double length = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (abs < MIN_COS * length) return NONE;
        return along > 0 ? BACK : FRONT;
    }
}
