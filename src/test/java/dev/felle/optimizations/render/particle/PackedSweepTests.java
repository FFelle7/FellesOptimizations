package dev.felle.optimizations.render.particle;

import static dev.felle.optimizations.TestSupport.check;

import java.util.Random;
import net.minecraft.core.Direction.Axis;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.Shapes;

/** Compare the packed sweep predicate with padded vanilla cursor bounds and actual VoxelShape clipping. */
public final class PackedSweepTests {
    private PackedSweepTests() {}

    public static void run() {
        for (int boundary : new int[]{16, -16, 0}) {
            for (Axis axis : Axis.values()) {
                for (int side : new int[]{-1, 1}) contact(boundary, axis, side);
            }
        }
        Random rng = new Random(4308);
        for (int i = 0; i < 10_000; i++) {
            double x = coordinate(rng), y = coordinate(rng), z = coordinate(rng);
            AABB box = new AABB(x, y, z, x + 0.2, y + 0.2, z + 0.2);
            double dx = rng.nextDouble() - 0.5, dy = rng.nextDouble() - 0.5, dz = rng.nextDouble() - 0.5;
            AABB swept = box.expandTowards(dx, dy, dz);
            int x0 = lower(swept.minX), x1 = upper(swept.maxX);
            int y0 = lower(swept.minY), y1 = upper(swept.maxY);
            int z0 = lower(swept.minZ), z1 = upper(swept.maxZ);
            boolean eligible = x0 == x1 && z0 == z1;
            boolean air = PackedCombatParticles.isSweptBoxAllAir(swept, (world, cx, cz, lo, hi) -> {
                check(eligible && cx == x0 && cz == z0 && lo == y0 && hi == y1, "wrong column or section range");
                return true;
            }, box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ, dx, dy, dz);
            check(air == eligible, "wrong fallback at sweep " + i);
        }
    }

    private static double coordinate(Random rng) {
        return 16 * (rng.nextInt(9) - 4) + rng.nextInt(16) + rng.nextInt(5) * 0.00000005;
    }

    private static int lower(double value) { return Math.floorDiv((int) Math.floor(value - 1e-7) - 1, 16); }
    private static int upper(double value) { return Math.floorDiv((int) Math.floor(value + 1e-7) + 1, 16); }

    private static AABB along(Axis axis, double low, double high) {
        return switch (axis) {
            case X -> new AABB(low, 8, 8, high, 8.25, 8.25);
            case Y -> new AABB(8, low, 8, 8.25, high, 8.25);
            case Z -> new AABB(8, 8, low, 8.25, 8.25, high);
        };
    }

    private static void contact(int boundary, Axis axis, int side) {
        // The owner block is on one side of the plane. Its shape protrudes half a block into air.
        int owner = side < 0 ? boundary - 1 : boundary;
        AABB block = side < 0 ? along(axis, owner, boundary + 0.5) : along(axis, boundary - 0.5, owner + 1);
        AABB particle = side < 0 ? along(axis, boundary + 0.75, boundary + 1) : along(axis, boundary - 1, boundary - 0.75);
        int occupied = Math.floorDiv(owner, 16);
        double move = side * 0.5;
        boolean skipped = PackedCombatParticles.isSweptBoxAllAir(axis, (a, x, z, lo, hi) -> switch (a) {
            case X -> x != occupied;
            case Y -> occupied < lo || occupied > hi;
            case Z -> z != occupied;
        }, particle.minX, particle.minY, particle.minZ, particle.maxX, particle.maxY, particle.maxZ,
            axis == Axis.X ? move : 0, axis == Axis.Y ? move : 0, axis == Axis.Z ? move : 0);
        var shape = Shapes.create(block);
        double reference = shape.collide(axis, particle, move);
        check(reference == side * 0.25, "fixture must hit adjacent shape");
        double packed = skipped ? move : shape.collide(axis, particle, move);
        check(packed == reference, "missed " + axis + " contact at " + boundary + " side " + side
            + ", expected " + reference + " got " + packed);
    }

    public static void main(String[] args) {
        run();
        System.out.println("Packed sweeps passed 18 shape contacts and 10000 seeded cursor comparisons");
    }
}
