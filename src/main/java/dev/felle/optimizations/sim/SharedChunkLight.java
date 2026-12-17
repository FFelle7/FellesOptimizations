package dev.felle.optimizations.sim;

import dev.felle.optimizations.core.ExperimentalFlags;
import dev.felle.optimizations.mixin.server.sharedlight.LevelLightEngineLayersAccessor;
import dev.felle.optimizations.mixin.server.sharedlight.LightEngineStorageAccessor;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.lang.ref.WeakReference;
import java.nio.ByteBuffer;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.RandomAccess;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Supplier;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.network.protocol.game.ClientboundLightUpdatePacketData;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ThreadedLevelLightEngine;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.lighting.LayerLightSectionStorage;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.lighting.LightEngine;

/**
 * Opt-in revision-sealed immutable chunk lighting serialization cache (S1-Light).
 *
 * <p>Owned strictly by the active logical server thread. Caches full-chunk {@link ClientboundLightUpdatePacketData}
 * snapshots keyed by {@code (LevelLightEngine identity, ChunkPos)} and validated against lock-free per-column sequence
 * counters maintained on every {@link LayerLightSectionStorage} mutation ({@code queueSectionData},
 * {@code markNewInconsistencies}, and {@code swapSectionMap}), covering both center-chunk edits and neighbor-propagated
 * sky/block lighting changes.
 *
 * <p>Recipient isolation: every returned {@link ClientboundLightUpdatePacketData} wraps fresh cloned {@link BitSet}s
 * and mutable recipient-local lists with copy-on-read 2048-byte section arrays.
 */
public final class SharedChunkLight {
    public static final String PROPERTY = "fellesopt.sharedChunkLight";
    public static final int MAX_ENTRIES = 512;
    public static final int MAX_BYTES = 16 * 1024 * 1024;

    // Unloaded engines must not keep an arena or dimension alive through the LRU.
    // Detached payloads are bounded by the same byte and entry limits until eviction.
    private static final class CacheKey extends WeakReference<LevelLightEngine> {
        final long chunkPosLong;
        final int hash;

        CacheKey(LevelLightEngine engine, long chunkPosLong) {
            super(engine);
            this.chunkPosLong = chunkPosLong;
            this.hash = System.identityHashCode(engine) * 31 + Long.hashCode(chunkPosLong);
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) return true;
            if (!(obj instanceof CacheKey other)) return false;
            LevelLightEngine engine = get();
            return engine != null && other.refersTo(engine) && this.chunkPosLong == other.chunkPosLong;
        }
    }

    /**
     * Lazily clone each payload on first access. Vanilla 26.3 also supports list edits. Materialize a private
     * list on the first edit, preserving the identities of any previous reads.
     */
    private static final class CopyOnReadByteList extends AbstractList<byte[]> implements RandomAccess {
        private static final byte[][] EMPTY = new byte[0][];
        private byte[][] shared;
        private byte[][] owned;
        private ArrayList<byte[]> edited;

        CopyOnReadByteList(byte[][] shared) {
            this.shared = shared;
        }

        @Override
        public byte[] get(int index) {
            if (edited != null) return edited.get(index);
            if (owned == null) {
                owned = new byte[shared.length][];
            }
            byte[] copy = owned[index];
            if (copy == null) {
                copy = shared[index].clone();
                owned[index] = copy;
            }
            return copy;
        }

        @Override
        public int size() {
            return edited == null ? shared.length : edited.size();
        }

        private ArrayList<byte[]> mutable() {
            if (edited == null) {
                edited = new ArrayList<>(this);
                shared = owned = null;
            }
            return edited;
        }

        @Override
        public byte[] set(int index, byte[] payload) {
            return mutable().set(index, payload);
        }

        @Override
        public void add(int index, byte[] payload) {
            mutable().add(index, payload);
            modCount++;
        }

        @Override
        public byte[] remove(int index) {
            byte[] removed = mutable().remove(index);
            modCount++;
            return removed;
        }
    }

    /** A packet can forward the sealed bytes, but cannot obtain or mutate their backing array. */
    public static final class SealedWire {
        private final ByteBuffer bytes;

        private SealedWire(byte[] privateBytes) {
            this.bytes = ByteBuffer.wrap(privateBytes).asReadOnlyBuffer();
        }

        public void writeTo(ByteBuf destination) {
            destination.writeBytes(bytes.duplicate());
        }
    }

    private static final class CachedLight {
        final long skyRev;
        final long blockRev;
        final Object epoch;
        final BitSet skyYMask;
        final BitSet blockYMask;
        final BitSet emptySkyYMask;
        final BitSet emptyBlockYMask;
        final byte[][] skyArrays;
        final byte[][] blockArrays;
        final SealedWire encodedWire;
        final int estimatedBytes;

        CachedLight(long skyRev, long blockRev, Object epoch, ClientboundLightUpdatePacketData built) {
            this.skyRev = skyRev;
            this.blockRev = blockRev;
            this.epoch = epoch;
            this.skyYMask = (BitSet) built.skyYMask().clone();
            this.blockYMask = (BitSet) built.blockYMask().clone();
            this.emptySkyYMask = (BitSet) built.emptySkyYMask().clone();
            this.emptyBlockYMask = (BitSet) built.emptyBlockYMask().clone();
            this.skyArrays = copyArrays(built.skyUpdates());
            this.blockArrays = copyArrays(built.blockUpdates());
            this.encodedWire = new SealedWire(encodeWireBytes(built));
            int bytes = 768 + this.encodedWire.bytes.capacity()
                + skyYMask.size() / 8 + blockYMask.size() / 8 + emptySkyYMask.size() / 8 + emptyBlockYMask.size() / 8;
            for (byte[] a : this.skyArrays) bytes += a.length + 32;
            for (byte[] a : this.blockArrays) bytes += a.length + 32;
            this.estimatedBytes = bytes;
        }

        private static byte[][] copyArrays(List<byte[]> src) {
            if (src.isEmpty()) return CopyOnReadByteList.EMPTY;
            byte[][] copies = new byte[src.size()][];
            for (int i = 0; i < src.size(); i++) {
                copies[i] = src.get(i).clone();
            }
            return copies;
        }

        private static byte[] encodeWireBytes(ClientboundLightUpdatePacketData data) {
            int est = 64 + (data.skyUpdates().size() + data.blockUpdates().size()) * 2052;
            ByteBuf buf = Unpooled.buffer(est);
            try {
                ClientboundLightUpdatePacketData.STREAM_CODEC.encode(buf, data);
                byte[] out = new byte[buf.readableBytes()];
                buf.readBytes(out);
                return out;
            } finally {
                buf.release();
            }
        }

        boolean matches(long sRev, long bRev, Object curEpoch) {
            return this.epoch == curEpoch && this.skyRev == sRev && this.blockRev == bRev;
        }

        ClientboundLightUpdatePacketData instantiateForRecipient() {
            List<byte[]> skyList = skyArrays.length == 0 ? new ArrayList<>() : new CopyOnReadByteList(skyArrays);
            List<byte[]> blockList = blockArrays.length == 0 ? new ArrayList<>() : new CopyOnReadByteList(blockArrays);
            ClientboundLightUpdatePacketData pkt = new ClientboundLightUpdatePacketData(
                (BitSet) skyYMask.clone(),
                (BitSet) blockYMask.clone(),
                (BitSet) emptySkyYMask.clone(),
                (BitSet) emptyBlockYMask.clone(),
                skyList,
                blockList
            );
            if ((Object) pkt instanceof WireCachedLightData wc) {
                wc.fellesopt$attachWire(encodedWire);
            }
            return pkt;
        }
    }

    private static final boolean SOLO_LIGHT_BYPASS = Boolean.parseBoolean(System.getProperty("fellesopt.soloLightBypass", "true"));
    private static final boolean SOLO_LIGHT_AUDIT = Boolean.getBoolean("fellesopt.soloLightAudit");
    static final int SOLO_AUDIT_LIMIT = 16;
    // Only the owner thread reads the live player count. Leave dedicated servers unchanged.
    private static MinecraftServer integrated;
    private static volatile long singleRecipientSkips;
    private static boolean auditingSolo;
    private static volatile long auditSamples, auditMatches, auditBytes, auditMismatches, auditErrors;
    private static volatile long skyDataSamples, blockDataSamples;
    private static volatile String auditFailure = "";

    static boolean bypassForRecipients(boolean requested, boolean local, int players) {
        return requested && local && players >= 0 && players <= 1;
    }

    public static boolean soloBypassRequested() { return SOLO_LIGHT_BYPASS; }
    public static long singleRecipientSkips() { return singleRecipientSkips; }
    public static boolean soloAuditRequested() { return SOLO_LIGHT_AUDIT; }
    public static int soloAuditLimit() { return SOLO_AUDIT_LIMIT; }
    public static String soloAuditFailure() { return auditFailure; }
    public static long soloAuditSamples() { return auditSamples; }
    public static long soloAuditMatches() { return auditMatches; }
    public static long soloAuditBytes() { return auditBytes; }
    public static long soloAuditMismatches() { return auditMismatches; }
    public static long soloAuditErrors() { return auditErrors; }
    public static long skyDataSamples() { return skyDataSamples; }
    public static long blockDataSamples() { return blockDataSamples; }

    static boolean auditPending(long attempted, long errors, long different) {
        return attempted < SOLO_AUDIT_LIMIT && errors == 0 && different == 0;
    }

    static boolean sameLightWire(byte[] original, byte[] fastBytes, byte[] materialized) {
        return java.util.Arrays.equals(original, fastBytes) && java.util.Arrays.equals(original, materialized);
    }

    // Sample one owner-thread packet without a second constructor call, world
    // read, cache publication, artificial hit or synthetic network send.
    private static void auditSolo(ClientboundLightUpdatePacketData original) {
        if (auditingSolo || !active || Thread.currentThread() != ownerThread || integrated == null
                || !auditPending(auditSamples, auditErrors, auditMismatches)) return;
        auditingSolo = true;
        auditSamples++;
        try {
            byte[] baseline = CachedLight.encodeWireBytes(original);
            CachedLight detached = new CachedLight(0L, 0L, new Object(), original);
            ClientboundLightUpdatePacketData recipient = detached.instantiateForRecipient();
            if (!((Object) recipient instanceof WireCachedLightData wire))
                throw new IllegalStateException("Missing light wire accessor");
            ByteBuf buffer = Unpooled.buffer(baseline.length);
            try {
                // encodeWireBytes sizes from mutable getters, which invalidate the
                // attached wire. Exercise the untouched fast writer directly first.
                if (!wire.fellesopt$tryWriteWire(buffer))
                    throw new IllegalStateException("Missing sealed light data");
                byte[] fastBytes = new byte[buffer.readableBytes()];
                buffer.readBytes(fastBytes);
                if (recipient.skyYMask() == original.skyYMask() || wire.fellesopt$tryWriteWire(buffer))
                    throw new IllegalStateException("Light accessor isolation failed");
                byte[] materialized = CachedLight.encodeWireBytes(recipient);
                // Mutate only the detached recipient. A sibling and the source
                // must still serialize to the exact original payload.
                recipient.skyYMask().flip(0);
                recipient.blockYMask().flip(0);
                recipient.emptySkyYMask().flip(0);
                recipient.emptyBlockYMask().flip(0);
                if (!recipient.skyUpdates().isEmpty()) {
                    recipient.skyUpdates().get(0)[0] ^= 1;
                    skyDataSamples++;
                }
                if (!recipient.blockUpdates().isEmpty()) {
                    recipient.blockUpdates().get(0)[0] ^= 1;
                    blockDataSamples++;
                }
                if (!sameLightWire(baseline, CachedLight.encodeWireBytes(original),
                        CachedLight.encodeWireBytes(detached.instantiateForRecipient())))
                    throw new IllegalStateException("Light recipient mutation escaped");
                auditBytes += baseline.length;
                if (sameLightWire(baseline, fastBytes, materialized)) auditMatches++;
                else auditMismatches++;
            } finally {
                buffer.release();
            }
        } catch (RuntimeException | LinkageError | AssertionError failure) {
            auditFailure = failure.getClass().getName();
            auditErrors++;
        } finally {
            auditingSolo = false;
        }
    }

    private static volatile Thread ownerThread;
    private static volatile boolean active;
    private static volatile Object epoch = new Object();
    private static Object cachedEpoch = epoch;
    private static boolean sealing, invalidated;

    // Owner-thread-only LRU cache (accessOrder = true)
    private static final LinkedHashMap<CacheKey, CachedLight> CACHE = new LinkedHashMap<>(128, 0.75f, true);
    private static long retainedBytes;
    private static long peakRetainedBytes;

    // Counters (owner-thread-only)
    private static long hits;
    private static long misses;
    private static long seals;
    private static long sealNanos;
    private static long cloneNanos;
    private static long staleInvalidations;
    private static long concurrentSkips;
    private static long evictions;
    private static long unloadEvictions;
    private static long fallbacks;
    private static long bytesAvoided;
    private static final LongAdder WIRE_FAST_WRITES = new LongAdder();

    public static void recordWireFastWrite() {
        WIRE_FAST_WRITES.increment();
    }

    public static long wireFastWrites() {
        return WIRE_FAST_WRITES.sum();
    }

    private SharedChunkLight() {}

    public static boolean enabledByFlag() {
        return ExperimentalFlags.sharedChunkLight()
            && !FabricLoader.getInstance().isModLoaded("vmp")
            && !FabricLoader.getInstance().isModLoaded("c2me")
            && !FabricLoader.getInstance().isModLoaded("scalablelux")
            && !FabricLoader.getInstance().isModLoaded("starlight");
    }

    public static boolean isActive() {
        return active;
    }

    public static void onServerStarting(MinecraftServer server) {
        if (!enabledByFlag()
            || !WireCachedLightData.class.isAssignableFrom(ClientboundLightUpdatePacketData.class)
            || !LevelLightEngineLayersAccessor.class.isAssignableFrom(LevelLightEngine.class)
            || !LightEngineStorageAccessor.class.isAssignableFrom(LightEngine.class)
            || !RevisionedLightStorage.class.isAssignableFrom(LayerLightSectionStorage.class)) return;
        ownerThread = server.getRunningThread();
        integrated = SOLO_LIGHT_BYPASS && !server.isDedicatedServer() ? server : null;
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
        if (cachedEpoch != epoch) clearInternal();
        LevelLightEngine engine = chunk.getLevel().getLightEngine();
        if (engine == null) return;
        CachedLight removed = CACHE.remove(new CacheKey(engine, chunk.getPos().pack()));
        if (removed != null) {
            retainedBytes -= removed.estimatedBytes;
            unloadEvictions++;
        }
    }

    /**
     * Resolves a full-chunk {@link ClientboundLightUpdatePacketData} from the bounded owner-thread cache, or builds and
     * seals a fresh snapshot via {@code originalBuilder} when absent or stale.
     */
    public static ClientboundLightUpdatePacketData getOrBuild(
        ChunkPos pos, LevelLightEngine engine, BitSet skyMask, BitSet blockMask,
        Supplier<ClientboundLightUpdatePacketData> originalBuilder
    ) {
        if (!active || Thread.currentThread() != ownerThread || pos == null || engine == null
            || skyMask != null || blockMask != null) {
            if (active && Thread.currentThread() == ownerThread && (skyMask != null || blockMask != null)) {
                fallbacks++;
            }
            return originalBuilder.get();
        }
        if (sealing || engine.getClass() != ThreadedLevelLightEngine.class
            || !(engine instanceof LevelLightEngineLayersAccessor layers)) {
            fallbacks++;
            return originalBuilder.get();
        }
        // A local packet has no other current recipient. Avoid sealing copies and
        // encoding a wire payload. A guest restores the normal revision checks on
        // the next packet. Light mutation tracking remains live in both modes.
        if (bypassForRecipients(SOLO_LIGHT_BYPASS, integrated != null,
                integrated == null ? 0 : integrated.getPlayerCount())) {
            if (!CACHE.isEmpty()) clearInternal();
            ClientboundLightUpdatePacketData packet = originalBuilder.get();
            singleRecipientSkips++;
            if (SOLO_LIGHT_AUDIT) auditSolo(packet);
            return packet;
        }
        RevisionedLightStorage skyStorage = storageOf(layers.fellesopt$skyEngine());
        RevisionedLightStorage blockStorage = storageOf(layers.fellesopt$blockEngine());
        if (layers.fellesopt$skyEngine() != null && skyStorage == null) {
            fallbacks++;
            return originalBuilder.get();
        }
        if (layers.fellesopt$blockEngine() != null && blockStorage == null) {
            fallbacks++;
            return originalBuilder.get();
        }

        long chunkKey = pos.pack();
        long skyRevBefore = skyStorage != null ? skyStorage.fellesopt$columnRevision(chunkKey) : 0L;
        long blockRevBefore = blockStorage != null ? blockStorage.fellesopt$columnRevision(chunkKey) : 0L;
        if (cachedEpoch != epoch) clearInternal();
        Object curEpoch = cachedEpoch;
        CacheKey key = new CacheKey(engine, chunkKey);

        // If neither layer is mid-swap (both even), attempt an O(1) cache hit.
        if (((skyRevBefore | blockRevBefore) & 1L) == 0L) {
            CachedLight existing = CACHE.get(key);
            if (existing != null) {
                if (curEpoch == epoch && existing.matches(skyRevBefore, blockRevBefore, curEpoch)) {
                    long t0 = System.nanoTime();
                    ClientboundLightUpdatePacketData out = existing.instantiateForRecipient();
                    cloneNanos += System.nanoTime() - t0;
                    hits++;
                    bytesAvoided += existing.encodedWire.bytes.capacity();
                    return out;
                }
                CACHE.remove(key);
                retainedBytes -= existing.estimatedBytes;
                staleInvalidations++;
            }
        } else {
            CachedLight existing = CACHE.remove(key);
            if (existing != null) {
                retainedBytes -= existing.estimatedBytes;
                staleInvalidations++;
            }
        }

        misses++;
        sealing = true;
        invalidated = false;
        try {
            return buildSnapshot(originalBuilder, skyStorage, blockStorage, skyRevBefore, blockRevBefore, curEpoch, key);
        } finally {
            sealing = false;
        }
    }

    private static ClientboundLightUpdatePacketData buildSnapshot(
        Supplier<ClientboundLightUpdatePacketData> originalBuilder,
        RevisionedLightStorage skyStorage, RevisionedLightStorage blockStorage,
        long skyRevBefore, long blockRevBefore, Object curEpoch, CacheKey key
    ) {
        long chunkKey = key.chunkPosLong;
        long t0 = System.nanoTime();
        ClientboundLightUpdatePacketData built = originalBuilder.get();
        long buildElapsed = System.nanoTime() - t0;

        long skyRevAfter = skyStorage != null ? skyStorage.fellesopt$columnRevision(chunkKey) : 0L;
        long blockRevAfter = blockStorage != null ? blockStorage.fellesopt$columnRevision(chunkKey) : 0L;
        // Only seal if both layers remained quiescent (even) and unchanged across the entire read.
        if (((skyRevBefore | blockRevBefore) & 1L) != 0L
            || skyRevBefore != skyRevAfter || blockRevBefore != blockRevAfter
            || invalidated || !active || curEpoch != epoch) {
            concurrentSkips++;
            return built;
        }

        CachedLight entry = new CachedLight(skyRevAfter, blockRevAfter, curEpoch, built);
        // A custom list or encoder may have run more owner callbacks during the copy.
        if (invalidated || !active || curEpoch != epoch
            || (skyStorage != null && skyStorage.fellesopt$columnRevision(chunkKey) != skyRevAfter)
            || (blockStorage != null && blockStorage.fellesopt$columnRevision(chunkKey) != blockRevAfter)) {
            concurrentSkips++;
            return built;
        }
        if (entry.estimatedBytes > MAX_BYTES) {
            fallbacks++;
            return built;
        }
        CachedLight prev = CACHE.put(key, entry);
        if (prev != null) retainedBytes -= prev.estimatedBytes;
        retainedBytes += entry.estimatedBytes;
        evictIfNeeded();
        if (retainedBytes > peakRetainedBytes) peakRetainedBytes = retainedBytes;
        seals++;
        sealNanos += buildElapsed;
        return entry.instantiateForRecipient();
    }

    private static RevisionedLightStorage storageOf(LightEngine<?, ?> layer) {
        if (layer == null) return null;
        if (!(layer instanceof LightEngineStorageAccessor acc)) return null;
        LayerLightSectionStorage<?> storage = acc.fellesopt$storage();
        return storage instanceof RevisionedLightStorage rev ? rev : null;
    }

    private static void evictIfNeeded() {
        if (CACHE.size() <= MAX_ENTRIES && retainedBytes <= MAX_BYTES) return;
        Iterator<Map.Entry<CacheKey, CachedLight>> it = CACHE.entrySet().iterator();
        while (it.hasNext() && (CACHE.size() > MAX_ENTRIES || retainedBytes > MAX_BYTES)) {
            Map.Entry<CacheKey, CachedLight> eldest = it.next();
            retainedBytes -= eldest.getValue().estimatedBytes;
            it.remove();
            evictions++;
        }
    }

    private static void clearInternal() {
        cachedEpoch = epoch;
        CACHE.clear();
        retainedBytes = 0L;
    }

    public static void resetCounters() {
        hits = misses = seals = sealNanos = cloneNanos = 0L;
        singleRecipientSkips = 0L;
        auditSamples = auditMatches = auditBytes = auditMismatches = auditErrors = 0L;
        skyDataSamples = blockDataSamples = 0L;
        auditFailure = "";
        staleInvalidations = concurrentSkips = evictions = unloadEvictions = fallbacks = bytesAvoided = 0L;
        WIRE_FAST_WRITES.reset();
        peakRetainedBytes = retainedBytes;
    }

    public static void clearForTests() {
        if (Thread.currentThread() == ownerThread) {
            clearInternal();
            resetCounters();
        }
    }

    public static long hits() { return hits; }
    public static long misses() { return misses; }
    public static long seals() { return seals; }
    public static long staleInvalidations() { return staleInvalidations; }
    public static long concurrentSkips() { return concurrentSkips; }
    public static long evictions() { return evictions; }
    public static long unloadEvictions() { return unloadEvictions; }
    public static long fallbacks() { return fallbacks; }
    public static long bytesAvoided() { return bytesAvoided; }
    public static int entries() { return CACHE.size(); }
    public static long retainedBytes() { return retainedBytes; }

    public static String summary() {
        long total = hits + misses;
        double hitPct = total > 0 ? (hits * 100.0) / total : 0.0;
        return String.format(Locale.ROOT,
            "SharedChunkLight: hits=%d misses=%d (%.2f%%) seals=%d seal_ms=%.3f clone_ms=%.3f wire_fast=%d "
                + "stale_inv=%d concurrent_skips=%d evictions=%d unload_evictions=%d fallbacks=%d "
                + "entries=%d retained_bytes=%d peak_bytes=%d bytes_avoided=%d solo_requested=%b single_recipient_skips=%d",
            hits, misses, hitPct, seals, sealNanos / 1e6, cloneNanos / 1e6, WIRE_FAST_WRITES.sum(),
            staleInvalidations, concurrentSkips, evictions, unloadEvictions, fallbacks,
            CACHE.size(), retainedBytes, peakRetainedBytes, bytesAvoided, SOLO_LIGHT_BYPASS, singleRecipientSkips);
    }
}
