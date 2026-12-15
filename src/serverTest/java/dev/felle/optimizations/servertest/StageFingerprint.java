package dev.felle.optimizations.servertest;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.chunk.ChunkAccess;

/** One-shot developer oracle only. Compare numeric IDs only for identical registries and loader inputs. */
public final class StageFingerprint {
    private static final int RADIUS = Integer.getInteger("fellesopt.testStageRadius", -1);

    private StageFingerprint() {}

    // Sample only the two columns implicated by the seed 624003 replay. Called from
    // the same task as the observed operation. Do not retain the chunk or enqueue reads.
    public static void sky(String stage, ChunkAccess chunk) {
        if (!Boolean.getBoolean("fellesopt.traceSkySources") || RADIUS != 4 ||
                chunk.getPos().x()!=44 || chunk.getPos().z()!=45) return;
        var source=chunk.getSkyLightSources();
        long start=System.nanoTime();
        int status=chunk.getPersistedStatus().getIndex();
        int h14=source==null ? Integer.MIN_VALUE : source.getLowestSourceY(14,0);
        int h15=source==null ? Integer.MIN_VALUE : source.getLowestSourceY(15,0);
        long end=System.nanoTime();
        System.out.println("SKY_SOURCE stage="+stage+" thread="+Thread.currentThread().threadId()
            +" start="+start+" end="+end+" status="+status+" x14="+h14+" x15="+h15);
    }

    public static void record(String stage, ChunkAccess chunk) {
        if (RADIUS < 0 || RADIUS > 16) return;
        var pos = chunk.getPos();
        if (Math.abs(pos.x() - 48) > RADIUS || Math.abs(pos.z() - 48) > RADIUS) return;
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            byte[] slab = new byte[4096 * Integer.BYTES];
            for (var section : chunk.getSections()) {
                int offset = 0;
                for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                    int id = Block.getId(section.getBlockState(x, y, z));
                    if (id < 0) throw new IllegalStateException("Unregistered block state");
                    slab[offset++] = (byte)(id >>> 24);
                    slab[offset++] = (byte)(id >>> 16);
                    slab[offset++] = (byte)(id >>> 8);
                    slab[offset++] = (byte)id;
                }
                digest.update(slab);
            }
            System.out.println("DENSITY_STAGE " + stage + " " + pos.x() + " " + pos.z() + " "
                + HexFormat.of().formatHex(digest.digest()));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
