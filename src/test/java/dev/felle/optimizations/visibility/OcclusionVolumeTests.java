package dev.felle.optimizations.visibility;

import static dev.felle.optimizations.TestSupport.check;

import dev.felle.optimizations.TestSupport;

public final class OcclusionVolumeTests {
    public static void main(String[] args) {
        TestSupport t = new TestSupport("OcclusionVolume");

        t.test("unknown space is empty", () -> {
            OcclusionVolume v = new OcclusionVolume();
            check(!v.isSolid(0, 0, 0), "origin should be empty");
            check(!v.isSolid(-1000, 64, 1000), "far block should be empty");
            check(v.sectionCount() == 0, "no sections");
        });

        t.test("set and clear single blocks, including negative coordinates", () -> {
            OcclusionVolume v = new OcclusionVolume();
            int[][] points = {{0, 0, 0}, {15, 15, 15}, {-1, -1, -1}, {-16, -64, 31}, {123456, 319, -98765}, {-30000000 / 16 * 16, 5, 7}};
            for (int[] p : points) v.setBlock(p[0], p[1], p[2], true);
            for (int[] p : points) check(v.isSolid(p[0], p[1], p[2]), "solid at " + p[0] + "," + p[1] + "," + p[2]);
            check(!v.isSolid(1, 0, 0), "neighbour stays empty");
            check(!v.isSolid(-2, -1, -1), "negative neighbour stays empty");
            for (int[] p : points) v.setBlock(p[0], p[1], p[2], false);
            for (int[] p : points) check(!v.isSolid(p[0], p[1], p[2]), "cleared at " + p[0] + "," + p[1] + "," + p[2]);
        });

        t.test("whole section bitset", () -> {
            OcclusionVolume v = new OcclusionVolume();
            long[] bits = new long[OcclusionVolume.WORDS];
            int i = OcclusionVolume.index(3, 4, 5);
            bits[i >>> 6] |= 1L << (i & 63);
            v.setSection(-2, 4, 7, bits);
            check(v.isSolid(-32 + 3, 64 + 4, 112 + 5), "bit maps to world position");
            check(!v.isSolid(-32 + 4, 64 + 4, 112 + 5), "other bits empty");
            v.setSection(-2, 4, 7, new long[OcclusionVolume.WORDS]);
            check(v.sectionCount() == 0, "all-zero section is dropped");
        });

        t.test("removeColumn drops every section of the chunk and nothing else", () -> {
            OcclusionVolume v = new OcclusionVolume();
            for (int y = -64; y < 320; y += 16) v.setBlock(5, y, -20, true);
            v.setBlock(5 + 16, 70, -20, true);
            v.setBlock(5, 70, -20 + 16, true);
            v.removeColumn(0, -2);
            for (int y = -64; y < 320; y += 16) check(!v.isSolid(5, y, -20), "removed at y=" + y);
            check(v.isSolid(21, 70, -20), "neighbour column x kept");
            check(v.isSolid(5, 70, -4), "neighbour column z kept");
        });

        t.test("cache does not return stale sections", () -> {
            OcclusionVolume v = new OcclusionVolume();
            v.setBlock(1, 1, 1, true);
            check(v.isSolid(1, 1, 1), "solid");
            v.clear();
            check(!v.isSolid(1, 1, 1), "cleared");
            v.setBlock(1, 1, 1, true);
            check(v.isSolid(1, 1, 1), "solid again");
        });

        t.test("full sections share storage until edited and can become empty", () -> {
            OcclusionVolume volume = new OcclusionVolume();
            long[] full = new long[OcclusionVolume.WORDS];
            java.util.Arrays.fill(full, -1L);
            volume.setSection(-1, -1, 0, full);
            volume.setSection(0, -1, 0, full);
            volume.setBlock(-1, -1, 0, false);
            check(!volume.isSolid(-1, -1, 0), "copy-on-write removes one block");
            check(volume.isSolid(15, -1, 0), "another all-solid section stays intact");
            check(java.util.Arrays.stream(full).allMatch(word -> word == -1L), "caller data stays full");
            volume.setSection(1, -1, 0, new long[OcclusionVolume.WORDS]);
            volume.setBlock(16, -16, 0, true);
            volume.setBlock(16, -16, 0, false);
            check(volume.sectionEmpty(16, -16, 0), "last cleared block removes the section");
            volume.removeColumn(-1, 0, -4, 19);
            check(volume.sectionEmpty(-1, -1, 0) && !volume.sectionEmpty(0, -1, 0), "bounded column removal");
        });
        t.finish();
    }
}
