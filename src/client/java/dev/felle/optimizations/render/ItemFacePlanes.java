package dev.felle.optimizations.render;

import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.Direction;
import org.joml.Matrix4fc;
import org.joml.Vector3fc;

/** World-space signed distances to the axis-aligned planes of a baked item, for one affine submit pose. */
public final class ItemFacePlanes {
    private final double determinant;
    private final double offsetX, offsetY, offsetZ;
    private final double marginX, marginY, marginZ;

    ItemFacePlanes(Matrix4fc m) {
        // Cross the other two columns to transform an oriented face normal, including mirrored transforms.
        double ax = m.m00(), ay = m.m01(), az = m.m02();
        double bx = m.m10(), by = m.m11(), bz = m.m12();
        double cx = m.m20(), cy = m.m21(), cz = m.m22();
        double nx = by * cz - bz * cy, ny = bz * cx - bx * cz, nz = bx * cy - by * cx;
        determinant = ax * nx + ay * ny + az * nz;
        offsetX = nx * m.m30() + ny * m.m31() + nz * m.m32();
        marginX = margin(nx, ny, nz);
        nx = cy * az - cz * ay; ny = cz * ax - cx * az; nz = cx * ay - cy * ax;
        offsetY = nx * m.m30() + ny * m.m31() + nz * m.m32();
        marginY = margin(nx, ny, nz);
        nx = ay * bz - az * by; ny = az * bx - ax * bz; nz = ax * by - ay * bx;
        offsetZ = nx * m.m30() + ny * m.m31() + nz * m.m32();
        marginZ = margin(nx, ny, nz);
    }

    private static double margin(double x, double y, double z) {
        return CubeCulling.MARGIN * Math.sqrt(x * x + y * y + z * z);
    }

    boolean hides(BakedQuad quad) {
        if (!Double.isFinite(determinant) || Math.abs(determinant) < 1.0e-12) return false;
        Vector3fc a = quad.position0(), b = quad.position1(), c = quad.position2(), d = quad.position3();
        Direction dir = quad.direction();
        int sign = dir.getAxisDirection().getStep();
        // For a plane at local coordinate p, dot(worldNormal, worldPosition) = offset + det * p.
        // Test distance first. Only candidate back faces need a planarity and triangle-winding check.
        return switch (dir.getAxis()) {
            case X -> behind(a.x(), sign, offsetX, marginX) && a.x() == b.x() && a.x() == c.x() && a.x() == d.x()
                && winding(sign, a.y(), a.z(), b.y(), b.z(), c.y(), c.z(), d.y(), d.z());
            case Y -> behind(a.y(), sign, offsetY, marginY) && a.y() == b.y() && a.y() == c.y() && a.y() == d.y()
                && winding(sign, a.z(), a.x(), b.z(), b.x(), c.z(), c.x(), d.z(), d.x());
            case Z -> behind(a.z(), sign, offsetZ, marginZ) && a.z() == b.z() && a.z() == c.z() && a.z() == d.z()
                && winding(sign, a.x(), a.y(), b.x(), b.y(), c.x(), c.y(), d.x(), d.y());
        };
    }

    private boolean behind(float coordinate, int sign, double offset, double margin) {
        return sign * (determinant * coordinate + offset) > margin;
    }

    private static boolean winding(int sign, double au, double av, double bu, double bv, double cu, double cv, double du, double dv) {
        double u = cu - au, v = cv - av;
        return sign * ((bu - au) * v - (bv - av) * u) > 0
            && sign * (u * (dv - av) - v * (du - au)) > 0;
    }
}
