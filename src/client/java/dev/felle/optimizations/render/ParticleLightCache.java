package dev.felle.optimizations.render;

import dev.felle.optimizations.core.Features;
import it.unimi.dsi.fastutil.HashCommon;
import java.util.Arrays;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.multiplayer.ClientLevel;

/** Base particle lighting shared only during one extraction on its owning thread. */
public final class ParticleLightCache {
    private static final int SIZE = 4096;
    private static final int[] STAMPS = new int[SIZE];
    private static final long[] KEYS = new long[SIZE];
    private static final int[] VALUES = new int[SIZE];
    private static final boolean MODDED_LIGHT = FabricLoader.getInstance().isModLoaded("fellesvisuals")
        || FabricLoader.getInstance().isModLoaded("lambdynlights");
    private static int generation;
    private static ClientLevel level;
    private static Thread owner;
    public static long hits, misses;

    private ParticleLightCache() {}

    public static boolean begin(ClientLevel world) {
        if (world == null || owner != null || MODDED_LIGHT || !Features.PARTICLE_LIGHT_CACHE.active()) return false;
        if (++generation == 0) {
            Arrays.fill(STAMPS, 0);
            generation = 1;
        }
        level = world;
        owner = Thread.currentThread();
        return true;
    }

    public static void end() {
        owner = null;
        level = null;
    }

    public static boolean active(ClientLevel world) { return owner == Thread.currentThread() && level == world; }

    public static int find(long key) {
        int index = index(key);
        if (STAMPS[index] == generation && KEYS[index] == key) {
            hits++;
            return VALUES[index];
        }
        misses++;
        return -1;
    }

    public static void store(long key, int value) {
        int index = index(key);
        KEYS[index] = key;
        VALUES[index] = value;
        STAMPS[index] = generation;
    }

    private static int index(long key) { return (int) HashCommon.mix(key) & (SIZE - 1); }
}
