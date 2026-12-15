package dev.felle.optimizations.sim;

import dev.felle.optimizations.core.ExperimentalFlags;
import dev.felle.optimizations.mixin.server.sharedsections.LevelChunkSectionCountsAccessor;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiConsumer;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;

/**
 * Opt-in live revision-sealed chunk section serialization cache (S1).
 *
 * <p>Owned strictly by the active logical server thread. Caches complete encoded {@link LevelChunkSection} wire bytes
 * keyed by section identity, block/fluid counts, exact {@link PalettedContainer} reference identities, monotonic
 * mutation revisions, raw-storage alias safety, and datapack/server epoch. Each recipient packet still writes into its
 * own fresh buffer, keeping heightmaps, block entities, and light updates completely recipient-local.
 */
public final class SharedChunkSections {
    public static final String PROPERTY = "fellesopt.sharedChunkSections";
    public static final int MAX_ENTRIES = 512;
    public static final int MAX_BYTES = 32 * 1024 * 1024;
    // Estimated charge for map node, backing table share, key, two palette references,
    // entry fields, byte array header and alignment. The world object graph is weak.
    private static final int ENTRY_OVERHEAD = 512;

    private static final ReferenceQueue<LevelChunkSection> RETIRED = new ReferenceQueue<>();

    private static final class SectionKey extends WeakReference<LevelChunkSection> {
        private final int hash;

        SectionKey(LevelChunkSection section) {
            super(section, RETIRED);
            hash = System.identityHashCode(section);
        }

        @Override public int hashCode() { return hash; }
        @Override public boolean equals(Object other) {
            if (other == this) return true;
            LevelChunkSection s = get();
            return s != null && (other instanceof SectionKey key && key.refersTo(s)
                    || other instanceof Lookup lookup && lookup.section == s);
        }
    }

    // Lookup lives only on the current stack. It cannot be stored as a map key.
    private record Lookup(LevelChunkSection section) {
        @Override public int hashCode() { return System.identityHashCode(section); }
        @Override public boolean equals(Object other) {
            return other instanceof SectionKey key && key.refersTo(section)
                || other instanceof Lookup lookup && lookup.section == section;
        }
    }

    private static final class CachedSection {
        final short nonEmptyBlockCount;
        final short fluidCount;
        final WeakReference<PalettedContainer<?>> statesRef;
        final long statesRev;
        final WeakReference<PalettedContainer<?>> biomesRef;
        final long biomesRev;
        final Object epoch;
        final boolean singletonAir;
        final byte[] payload;

        CachedSection(short nonEmptyBlockCount, short fluidCount,
                      PalettedContainer<?> statesRef, long statesRev,
                      PalettedContainer<?> biomesRef, long biomesRev,
                      Object epoch, boolean singletonAir, byte[] payload) {
            this.nonEmptyBlockCount = nonEmptyBlockCount;
            this.fluidCount = fluidCount;
            this.statesRef = new WeakReference<>(statesRef);
            this.statesRev = statesRev;
            this.biomesRef = new WeakReference<>(biomesRef);
            this.biomesRev = biomesRev;
            this.epoch = epoch;
            this.singletonAir = singletonAir;
            this.payload = payload;
        }

        boolean matches(short nonEmpty, short fluid,
                        PalettedContainer<?> states, long sRev,
                        PalettedContainer<?> biomes, long bRev,
                        Object curEpoch) {
            return this.epoch == curEpoch
                && this.nonEmptyBlockCount == nonEmpty
                && this.fluidCount == fluid
                && this.statesRef.refersTo(states)
                && this.statesRev == sRev
                && this.biomesRef.refersTo(biomes)
                && this.biomesRev == bRev;
        }

        int charge() { return ENTRY_OVERHEAD + payload.length; }
    }

    private static volatile Thread ownerThread;
    private static MinecraftServer integrated;
    private static long singleRecipientSkips;

    static boolean shouldShare(boolean local, int players) { return !local || players > 1; }

    /** Called at the packet writer on the server owner. Do not copy solo chunks into the LRU. */
    public static boolean canSharePacket() {
        if (!active || Thread.currentThread() != ownerThread) return false;
        if (integrated == null || shouldShare(true, integrated.getPlayerCount())) return true;
        if (!sealing && !CACHE.isEmpty()) clearInternal();
        singleRecipientSkips++;
        return false;
    }

    public static long singleRecipientSkips() { return singleRecipientSkips; }
    private static volatile boolean active;
    private static volatile Object epoch = new Object();
    private static Object cachedEpoch = epoch;
    private static boolean sealing, invalidated;
    private static final ThreadLocal<Integer> INTERNAL_RAW_READ_DEPTH = ThreadLocal.withInitial(() -> 0);
    private static final Field CONTAINER_DATA_FIELD = resolveDataField();

    private static Field resolveDataField() {
        try {
            Field f = PalettedContainer.class.getDeclaredField("data");
            f.setAccessible(true);
            return f;
        } catch (Throwable t) {
            org.slf4j.LoggerFactory.getLogger("FellesOptSharedSections").warn("Failed to resolve PalettedContainer.data", t);
            return null;
        }
    }

    public static boolean isContainerStorageExposed(PalettedContainer<?> container) {
        if (CONTAINER_DATA_FIELD == null) return true; // fail closed if reflection unavailable
        try {
            Object data = CONTAINER_DATA_FIELD.get(container);
            return !(data instanceof TrackedBitStorage tracked) || tracked.fellesopt$rawExposed();
        } catch (Throwable t) {
            org.slf4j.LoggerFactory.getLogger("FellesOptSharedSections").warn("Failed to read PalettedContainer.data", t);
            return true;
        }
    }

    // Owner-thread-only LRU cache (accessOrder = true)
    private static final LinkedHashMap<SectionKey, CachedSection> CACHE =
        new LinkedHashMap<>(128, 0.75f, true);
    private static long retainedBytes;
    private static long peakRetainedBytes;

    // Counters (owner-thread-only)
    private static long hits;
    private static long misses;
    private static long seals;
    private static long sealNanos;
    private static long copyNanos;
    private static long staleInvalidations;
    private static long evictions;
    private static long unloadEvictions;
    private static long fallbacks;
    private static long aliasDisqualifications;
    private static long bytesCopied;
    private static long singletonAirHits;
    private static long mixedHits;
    private static long singletonAirSeals;
    private static long mixedSeals;

    private SharedChunkSections() {}

    public static boolean enabledByFlag() {
        return ExperimentalFlags.sharedChunkSections()
            && !FabricLoader.getInstance().isModLoaded("vmp")
            && !FabricLoader.getInstance().isModLoaded("c2me");
    }

    public static boolean isActive() {
        return active;
    }

    public static void onServerStarting(MinecraftServer server) {
        if (!enabledByFlag() || CONTAINER_DATA_FIELD == null
            || !TrackedBitStorage.class.isAssignableFrom(CONTAINER_DATA_FIELD.getType())
            || !TrackedBitStorage.class.isAssignableFrom(SimpleBitStorage.class)
            || !RevisionedPalette.class.isAssignableFrom(PalettedContainer.class)
            || !LevelChunkSectionCountsAccessor.class.isAssignableFrom(LevelChunkSection.class)) return;
        ownerThread = server.getRunningThread();
        integrated = server.isDedicatedServer() ? null : server;
        epoch = new Object();
        clearInternal();
        resetCounters();
        active = true;
    }

    public static void onServerStopped(MinecraftServer server) {
        active = false;
        epoch = new Object();
        clearInternal();
        ownerThread = null;
        integrated = null;
    }

    public static void onDataPackReloadStart() {
        if (!active) return;
        epoch = new Object();
        if (Thread.currentThread() == ownerThread) clearInternal();
    }

    public static void onChunkUnload(LevelChunk chunk) {
        if (!active || chunk == null || Thread.currentThread() != ownerThread) return;
        if (sealing) invalidated = true;
        maintain();
        for (LevelChunkSection section : chunk.getSections()) {
            if (section == null) continue;
            CachedSection removed = CACHE.remove(new Lookup(section));
            if (removed != null) {
                retainedBytes -= removed.charge();
                unloadEvictions++;
            }
        }
    }

    public static void enterInternalRawRead() {
        INTERNAL_RAW_READ_DEPTH.set(INTERNAL_RAW_READ_DEPTH.get() + 1);
    }

    public static void exitInternalRawRead() {
        int next = INTERNAL_RAW_READ_DEPTH.get() - 1;
        if (next <= 0) INTERNAL_RAW_READ_DEPTH.remove();
        else INTERNAL_RAW_READ_DEPTH.set(next);
    }

    public static boolean isInternalRawRead() {
        return INTERNAL_RAW_READ_DEPTH.get() > 0;
    }

    /**
     * Attempts to serialize {@code section} into {@code destination} via the bounded owner-thread cache.
     *
     * <p>Returns {@code true} if bytes were written into {@code destination}; returns {@code false} if the caller
     * must fall back to the original {@code section.write(destination)} path.
     */
    public static boolean tryWrite(LevelChunkSection section, short nonEmptyBlockCount, short fluidCount,
                                   FriendlyByteBuf destination,
                                   BiConsumer<LevelChunkSection, FriendlyByteBuf> originalWriter) {
        if (!active || Thread.currentThread() != ownerThread) {
            return false;
        }
        if (sealing || section == null || destination == null
            || section.getClass() != LevelChunkSection.class
            || destination.getClass() != FriendlyByteBuf.class) {
            fallbacks++;
            return false;
        }
        var statesObj = section.getStates();
        var biomesObj = section.getBiomes();
        if (statesObj == null || biomesObj == null
            || statesObj.getClass() != PalettedContainer.class
            || biomesObj.getClass() != PalettedContainer.class) {
            fallbacks++;
            return false;
        }
        if (!(statesObj instanceof RevisionedPalette statesRevObj)
            || !(biomesObj instanceof RevisionedPalette biomesRevObj)) {
            fallbacks++;
            return false;
        }
        maintain();
        Lookup key = new Lookup(section);
        if (statesRevObj.fellesopt$hasExposedStorage() || biomesRevObj.fellesopt$hasExposedStorage()) {
            CachedSection removed = CACHE.remove(key);
            if (removed != null) retainedBytes -= removed.charge();
            aliasDisqualifications++;
            fallbacks++;
            return false;
        }

        PalettedContainer<?> states = statesObj;
        PalettedContainer<?> biomes = (PalettedContainer<?>) biomesObj;
        long sRev = statesRevObj.fellesopt$wireRevision();
        long bRev = biomesRevObj.fellesopt$wireRevision();
        Object curEpoch = cachedEpoch;
        boolean singletonAir = nonEmptyBlockCount == 0 && states.bitsPerEntry() == 0;

        CachedSection existing = CACHE.get(key);
        if (existing != null) {
            if (existing.matches(nonEmptyBlockCount, fluidCount, states, sRev, biomes, bRev, curEpoch)) {
                if (destination.writableBytes() < existing.payload.length || curEpoch != epoch) {
                    fallbacks++;
                    return false;
                }
                long t0 = System.nanoTime();
                destination.writeBytes(existing.payload);
                copyNanos += System.nanoTime() - t0;
                hits++;
                bytesCopied += existing.payload.length;
                if (existing.singletonAir) singletonAirHits++;
                else mixedHits++;
                return true;
            }
            // Stale entry (mutation, resize, count change, or epoch bump): evict immediately.
            CACHE.remove(key);
            retainedBytes -= existing.charge();
            staleInvalidations++;
        }

        misses++;
        int size = section.getSerializedSize();
        if (size <= 0 || size > MAX_BYTES - ENTRY_OVERHEAD || destination.writableBytes() < size) {
            fallbacks++;
            return false;
        }

        long t0 = System.nanoTime();
        int start = destination.writerIndex();
        // A downstream wrapper can emit a different length or trigger a palette edit. Once called, its
        // output belongs to this recipient. Never signal "retry" or publish an unverifiable snapshot.
        sealing = true;
        invalidated = false;
        try {
            originalWriter.accept(section, destination);
        } finally {
            sealing = false;
        }
        if (invalidated || !active || destination.writerIndex() - start != size || curEpoch != epoch
            || states != section.getStates() || biomes != section.getBiomes()
            || sRev != statesRevObj.fellesopt$wireRevision() || bRev != biomesRevObj.fellesopt$wireRevision()
            || statesRevObj.fellesopt$hasExposedStorage() || biomesRevObj.fellesopt$hasExposedStorage()) {
            fallbacks++;
            return true;
        }
        byte[] encoded = new byte[size];
        destination.getBytes(start, encoded);
        long elapsed = System.nanoTime() - t0;
        sealNanos += elapsed;
        seals++;
        if (singletonAir) singletonAirSeals++;
        else mixedSeals++;

        CachedSection entry = new CachedSection(
            nonEmptyBlockCount, fluidCount, states, sRev, biomes, bRev, curEpoch, singletonAir, encoded);
        evictForInsert(entry.charge());
        CachedSection previous = CACHE.put(new SectionKey(section), entry);
        if (previous != null) retainedBytes -= previous.charge();
        retainedBytes += entry.charge();
        if (retainedBytes > peakRetainedBytes) peakRetainedBytes = retainedBytes;

        bytesCopied += size;
        return true;
    }

    private static void evictForInsert(int incomingBytes) {
        Iterator<Map.Entry<SectionKey, CachedSection>> it = CACHE.entrySet().iterator();
        while (it.hasNext() && (CACHE.size() >= MAX_ENTRIES || retainedBytes + incomingBytes > MAX_BYTES)) {
            Map.Entry<SectionKey, CachedSection> oldest = it.next();
            retainedBytes -= oldest.getValue().charge();
            it.remove();
            evictions++;
        }
    }

    private static void maintain() {
        if (cachedEpoch != epoch) clearInternal();
        for (var key = RETIRED.poll(); key != null; key = RETIRED.poll()) {
            CachedSection removed = CACHE.remove(key);
            if (removed != null) {
                retainedBytes -= removed.charge();
                evictions++;
            }
        }
    }

    private static void clearInternal() {
        cachedEpoch = epoch;
        CACHE.clear();
        while (RETIRED.poll() != null) { /* detached keys from the previous generation */ }
        retainedBytes = 0L;
    }

    public static void resetCounters() {
        singleRecipientSkips = 0L;
        hits = misses = seals = sealNanos = copyNanos = 0L;
        staleInvalidations = evictions = unloadEvictions = fallbacks = aliasDisqualifications = 0L;
        bytesCopied = singletonAirHits = mixedHits = singletonAirSeals = mixedSeals = 0L;
        peakRetainedBytes = retainedBytes;
    }

    public static int entries() { return CACHE.size(); }
    public static long retainedBytes() { return retainedBytes; }
    public static long peakRetainedBytes() { return peakRetainedBytes; }
    public static long hits() { return hits; }
    public static long misses() { return misses; }
    public static long seals() { return seals; }
    public static long staleInvalidations() { return staleInvalidations; }
    public static long evictions() { return evictions; }
    public static long unloadEvictions() { return unloadEvictions; }
    public static long aliasDisqualifications() { return aliasDisqualifications; }

    public static String summary() {
        return String.format(Locale.ROOT,
            "SharedChunkSections: entries=%d retained=%dB peak=%dB hits=%d (air=%d mixed=%d) misses=%d "
                + "seals=%d (air=%d mixed=%d) seal_ms=%.3f copy_ms=%.3f stale=%d evictions=%d "
                + "unload_evictions=%d alias_disq=%d fallbacks=%d bytes_copied=%d",
            CACHE.size(), retainedBytes, peakRetainedBytes, hits, singletonAirHits, mixedHits, misses,
            seals, singletonAirSeals, mixedSeals, sealNanos / 1e6, copyNanos / 1e6,
            staleInvalidations, evictions, unloadEvictions, aliasDisqualifications, fallbacks, bytesCopied);
    }
}
