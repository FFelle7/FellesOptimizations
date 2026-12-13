package dev.felle.optimizations.visibility;

import static dev.felle.optimizations.TestSupport.check;

import dev.felle.optimizations.TestSupport;
import java.util.Random;

public final class RaycastTests {
    public static void main(String[] args) {
        TestSupport t = new TestSupport("Raycast");

        t.test("open air is clear", () -> {
            OcclusionVolume v = new OcclusionVolume();
            check(Raycaster.clear(v, 0.5, 64.5, 0.5, 30.5, 70.2, -12.7), "empty world");
        });

        t.test("a wall blocks the ray, a gap lets it through", () -> {
            OcclusionVolume v = wallAtX(10, -5, 5, 60, 70);
            check(!Raycaster.clear(v, 0.5, 65.5, 0.5, 20.5, 65.5, 0.5), "wall blocks");
            v.setBlock(10, 65, 0, false);
            check(Raycaster.clear(v, 0.5, 65.5, 0.5, 20.5, 65.5, 0.5), "hole lets through");
        });

        t.test("start and end blocks are never tested", () -> {
            OcclusionVolume v = new OcclusionVolume();
            v.setBlock(0, 64, 0, true);
            v.setBlock(5, 64, 0, true);
            check(Raycaster.clear(v, 0.5, 64.5, 0.5, 5.5, 64.5, 0.5), "solid start and end blocks are ignored");
            v.setBlock(3, 64, 0, true);
            check(!Raycaster.clear(v, 0.5, 64.5, 0.5, 5.5, 64.5, 0.5), "block in between still blocks");
        });

        t.test("negative coordinates and every direction", () -> {
            OcclusionVolume v = new OcclusionVolume();
            v.setBlock(-10, 60, -10, true);
            check(!Raycaster.clear(v, -10.5 + 5, 60.5, -10.5 + 5, -10.5 - 5, 60.5, -10.5 - 5), "diagonal through a negative block");
            check(!Raycaster.clear(v, -9.5, 70.5, -9.5, -9.5, 50.5, -9.5), "straight down");
            check(!Raycaster.clear(v, -9.5, 50.5, -9.5, -9.5, 70.5, -9.5), "straight up");
            check(Raycaster.clear(v, -8.5, 50.5, -9.5, -8.5, 70.5, -9.5), "next column is open");
        });

        t.test("ray matches brute-force sampling on random worlds", () -> {
            Random r = new Random(42);
            int mismatches = 0;
            for (int world = 0; world < 40; world++) {
                OcclusionVolume v = new OcclusionVolume();
                for (int i = 0; i < 400; i++) v.setBlock(r.nextInt(20) - 10, r.nextInt(20) + 50, r.nextInt(20) - 10, true);
                for (int ray = 0; ray < 50; ray++) {
                    double x0 = r.nextDouble() * 20 - 10, y0 = r.nextDouble() * 20 + 50, z0 = r.nextDouble() * 20 - 10;
                    double x1 = r.nextDouble() * 20 - 10, y1 = r.nextDouble() * 20 + 50, z1 = r.nextDouble() * 20 - 10;
                    boolean expected = bruteForce(v, x0, y0, z0, x1, y1, z1);
                    boolean actual = Raycaster.clear(v, x0, y0, z0, x1, y1, z1);
                    if (expected != actual && !grazesEdge(v, x0, y0, z0, x1, y1, z1)) mismatches++;
                }
            }
            check(mismatches == 0, mismatches + " rays disagree with brute force");
        });

        t.test("box behind a wall is hidden, box in the open is visible", () -> {
            OcclusionVolume v = wallAtX(10, -10, 10, 50, 80);
            check(!Raycaster.boxVisible(v, 0.5, 65.6, 0.5, 15.2, 64, -0.3, 15.8, 65.8, 0.3), "zombie behind the wall");
            check(Raycaster.boxVisible(v, 0.5, 65.6, 0.5, 5.2, 64, -0.3, 5.8, 65.8, 0.3), "zombie in front of the wall");
        });

        t.test("a box peeking past the wall edge is visible", () -> {
            OcclusionVolume v = wallAtX(10, -10, 10, 50, 80);
            // Wall blocks cover z -10..11. The line to this box's centre (z 17) crosses x=10 at z 10.95, inside the wall;
            // the line to its far corner (z ~19) crosses at z ~12.4, past the wall's end.
            check(!Raycaster.clear(v, 0.5, 65.6, 0.5, 15.5, 64.9, 17.0), "centre is behind the wall");
            check(Raycaster.boxVisible(v, 0.5, 65.6, 0.5, 15.2, 64, 15.0, 15.8, 65.8, 19.0), "only its corner is in view");
        });

        t.test("camera inside the box is visible", () -> {
            OcclusionVolume v = wallAtX(1, -10, 10, 50, 80);
            check(Raycaster.boxVisible(v, 0.5, 65.6, 0.5, 0, 64, 0, 1, 66, 1), "camera inside");
        });

        t.test("very long rays count as visible", () -> {
            OcclusionVolume v = wallAtX(10, -10, 10, 50, 80);
            check(Raycaster.clear(v, 0.5, 65.5, 0.5, 2000.5, 65.5, 0.5), "beyond the trace limit");
        });

        t.finish();
    }

    static OcclusionVolume wallAtX(int x, int z0, int z1, int y0, int y1) {
        OcclusionVolume v = new OcclusionVolume();
        for (int z = z0; z <= z1; z++) for (int y = y0; y <= y1; y++) v.setBlock(x, y, z, true);
        return v;
    }

    /** Dense sampling along the segment, ignoring the start and end blocks. */
    static boolean bruteForce(OcclusionVolume v, double x0, double y0, double z0, double x1, double y1, double z1) {
        int sx = (int) Math.floor(x0), sy = (int) Math.floor(y0), sz = (int) Math.floor(z0);
        int ex = (int) Math.floor(x1), ey = (int) Math.floor(y1), ez = (int) Math.floor(z1);
        int steps = 20000;
        for (int i = 1; i < steps; i++) {
            double f = i / (double) steps;
            int bx = (int) Math.floor(x0 + (x1 - x0) * f), by = (int) Math.floor(y0 + (y1 - y0) * f), bz = (int) Math.floor(z0 + (z1 - z0) * f);
            if (bx == sx && by == sy && bz == sz) continue;
            if (bx == ex && by == ey && bz == ez) return true; // ray stops when it reaches the end block
            if (v.isSolid(bx, by, bz)) return false;
        }
        return true;
    }

    /** Rays that pass within a hair of a block edge may legitimately differ between sampling and exact marching. */
    static boolean grazesEdge(OcclusionVolume v, double x0, double y0, double z0, double x1, double y1, double z1) {
        double e = 1.0e-3;
        boolean a = bruteForce(v, x0 + e, y0 + e, z0 + e, x1 + e, y1 + e, z1 + e);
        boolean b = bruteForce(v, x0 - e, y0 - e, z0 - e, x1 - e, y1 - e, z1 - e);
        return a != b;
    }
}
