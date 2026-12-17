package dev.felle.optimizations.core;

import static dev.felle.optimizations.TestSupport.check;
import static dev.felle.optimizations.core.AquiferRankCompatibility.*;

import dev.felle.optimizations.TestSupport;
import dev.felle.optimizations.sim.worldgen.AquiferRanks;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;

/** Pure fixtures for the opt-in boundary and the production kernel, without a world or loader. */
final class AquiferRankChecks {
    private AquiferRankChecks() {}

    static void register(TestSupport tests) {
        tests.test("aquifer opt-in requires the reviewed owner and active fast fill", () -> {
            check(startup(true, false, true, false, false).isEmpty(), "expected admission");
            check(!startup(false, false, true, false, false).isEmpty(), "disabled");
            check(!startup(true, true, true, false, false).isEmpty(), "safe");
            check(!startup(true, false, false, false, false).isEmpty(), "no fast fill");
            check(!startup(true, false, true, true, false).isEmpty(), "parallel");
            check(!startup(true, false, true, false, true).isEmpty(), "competing hook");
            check(knownPacks(List.of("vanilla", "fabric-convention-tags-v2", "fclient")), "expected packs");
            check(!knownPacks(List.of("vanilla", "fclient", "fclient")), "duplicate pack");
            check(!knownPacks(List.of("vanilla", "fabric-convention-tags-v2", "fclient", "extra")), "custom pack");
        });
        tests.test("aquifer query requires an exact aligned overworld volume", () -> {
            int[] p = {16,384,16,1,1,1,-8192,-64,8192,-8192,8192};
            check(accepted(p), "matched full chunk");
            for (int i=0; i<p.length; i++) {
                p[i]++;
                check(!accepted(p), "unexpected volume field " + i);
                p[i]--;
            }
            p[6] = p[9] = -1;
            check(!accepted(p), "misaligned block origin");
        });
        tests.test("partial or pending rank integration cannot run", () -> {
            var decisions = new HashMap<String, String>();
            String prefix = "dev.felle.optimizations.mixin.server.worldgen.";
            String game = "@net.minecraft.world.level.levelgen.";
            for (String m : List.of("AquiferRankMixin", "FastNoiseAquiferMixin"))
                decisions.put(prefix + m + game + "Aquifer$NoiseBasedAquifer", "applied");
            for (String m : List.of("AquiferRankFillMixin", "FastDoFillMixin"))
                decisions.put(prefix + m + game + "NoiseBasedChunkGenerator", "applied");
            check(applied(decisions), "full integration");
            for (String k : List.copyOf(decisions.keySet())) {
                decisions.remove(k);
                check(!applied(decisions), "missing " + k);
                decisions.put(k, "pending");
                check(!applied(decisions), "pending " + k);
                decisions.put(k, "applied");
            }
        });
        tests.test("all 3072 positions in a grid cell agree with an independent full sort", () -> {
            var cache = new AquiferRanks();
            long[] sites = grid();
            long[] original = sites.clone();
            for (int y=-1; y<=10; y++) for (int z=-11; z<=4; z++) for (int x=-11; x<=4; x++) {
                int[] actual = rank(cache, sites, x,y,z);
                check(actual != null, "unexpected fallback");
                long[] sorted = new long[12];
                int visit = 0;
                for (int i=0; i<2; i++) for (int j=0; j<3; j++) for (int k=0; k<2; k++) {
                    int dx = i*16-12-x, dy = j*12-8-y, dz = k*16-12-z;
                    int distance = dx*dx + dy*dy + dz*dz;
                    sorted[visit] = ((long)distance << 32) | ((11-visit) << 16) | (j*4+k*2+i);
                    visit++;
                }
                Arrays.sort(sorted);
                for (int j=0; j<4; j++) {
                    check(actual[j] == sorted[j] >>> 32, "wrong squared distance");
                    check(actual[j+4] == (sorted[j] & 65535), "wrong absolute site");
                }
            }
            check(cache.hits == 3072 && cache.misses == 0 && Arrays.equals(sites, original), "state");
            check(Arrays.equals(rank(cache,sites,-4,10,-4), new int[]{164,164,164,164,11,9,7,5}),
                    "eight-way tie at fourth place");
        });
        tests.test("each cold site delegates, and rejected owners preserve live results", () -> {
            for (int i=0; i<12; i++) {
                var cache = new AquiferRanks();
                long[] sites = grid();
                long original = sites[i];
                sites[i] = Long.MAX_VALUE;
                check(rank(cache, sites, -4,10,-4) == null && sites[i] == Long.MAX_VALUE, "cold site " + i);
                sites[i] = original;
                int[] active = rank(cache, sites, -4,10,-4);
                int[] copy = active.clone();
                check(rank(cache, sites.clone(), -4,10,-4) == null, "owner mismatch");
                check(rank(cache, sites, -4,11,-4) == null, "partial vertical refill");
                check(Arrays.equals(copy, active), "fallback wrote scratch");
                check(Arrays.equals(copy, rank(cache,sites,-4,10,-4)), "damaged prior tile");
                check(cache.hits == 2 && cache.misses == 3, "rank accounting");
            }
        });
    }

    private static boolean accepted(int[] p) {
        return supportedVolume(p[0],p[1],p[2],p[3],p[4],p[5],p[6],p[7],p[8],p[9],p[10]);
    }

    private static int[] rank(AquiferRanks q, long[] positions, int x, int y, int z) {
        return q.rank(positions,2,2,-1,-1,-1,x,y,z);
    }

    private static long[] grid() {
        long[] result = new long[16];
        for (int i=0; i<16; i++) {
            int x = (i&1)*16-12, z = (i>>1&1)*16-12, y = (i>>2)*12-8;
            result[i] = ((x & 0x3ffffffL)<<38) | ((z & 0x3ffffffL)<<12) | (y & 4095);
        }
        result[15] = Long.MAX_VALUE;
        return result;
    }
}
