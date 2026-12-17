package dev.felle.optimizations.sim;

import static dev.felle.optimizations.TestSupport.check;

import dev.felle.optimizations.TestSupport;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LightChunk;
import net.minecraft.world.level.chunk.LightChunkGetter;
import net.minecraft.world.level.lighting.DataLayerStorageMap;
import net.minecraft.world.level.lighting.LayerLightSectionStorage;
import net.minecraft.world.level.lighting.SkyLightSectionStorage;

/**
 * Differential tests driven through the real, unmodified vanilla LayerLightSectionStorage write protocol:
 * copy-on-first-write via changedSections, section add/remove with neighbor counts, queued and retained data.
 * The tracked map mirrors DataLayerStorageMapCowMixin and swap() mirrors LayerLightSectionStorageCowMixin, so
 * vanilla's shallow copy() and the COW snapshot are published from the same updating state.
 */
final class CowLightStorageDifferentialTest {
    private static final int RADIUS = 2;
    private static final int MIN_Y = -2, MAX_Y = 5;

    private static final LightChunkGetter NO_CHUNKS = new LightChunkGetter() {
        @Override public LightChunk getChunkForLighting(int x, int z) { return null; }
        @Override public BlockGetter getLevel() { return null; }
    };

    private CowLightStorageDifferentialTest() {}

    static void add(TestSupport t) {
        t.test("vanilla protocol: COW publication equals copy() and published layers never change",
                CowLightStorageDifferentialTest::blockProtocol);
        t.test("vanilla protocol: concurrent readers never see a published layer change",
                CowLightStorageDifferentialTest::concurrentProtocol);
        t.test("vanilla protocol: visible sky reads equal getLightValue(pos, false)",
                CowLightStorageDifferentialTest::skyParity);
        t.test("retained remove + readd before swap never aliases published layer",
                CowLightStorageDifferentialTest::retainedRemoveReaddDoesNotAliasPublished);
        t.test("read-only proxy maps reflect live COW snapshot and clone() safely",
                CowLightStorageDifferentialTest::readOnlyProxyMapsReflectLiveSnapshot);
    }

    /** Mirrors DataLayerStorageMapCowMixin's tracking on the updating map. */
    static final class TrackedMap extends DataLayerStorageMap<TrackedMap> {
        private final LongSet dirty;

        TrackedMap(Long2ObjectOpenHashMap<DataLayer> map, LongSet dirty) {
            super(map);
            this.dirty = dirty;
        }

        Long2ObjectOpenHashMap<DataLayer> raw() { return map; }

        @Override public TrackedMap copy() { return new TrackedMap(map.clone(), null); }
        @Override public DataLayer copyDataLayer(long p) { mark(p); return super.copyDataLayer(p); }
        @Override public void setLayer(long p, DataLayer layer) { mark(p); super.setLayer(p, layer); }
        @Override public DataLayer removeLayer(long p) { mark(p); return super.removeLayer(p); }

        private void mark(long p) {
            if (dirty != null) dirty.add(p);
        }
    }

    static final class BlockHarness extends LayerLightSectionStorage<TrackedMap> {
        private final LongOpenHashSet dirty;
        private final CowLightSectionSnapshot.Updater updater = new CowLightSectionSnapshot.Updater();
        volatile CowLightSectionSnapshot cow = CowLightSectionSnapshot.empty(Integer.MAX_VALUE);
        boolean vanillaSwapped;

        BlockHarness(LongOpenHashSet dirty) {
            super(LightLayer.BLOCK, NO_CHUNKS, new TrackedMap(new Long2ObjectOpenHashMap<>(), dirty));
            this.dirty = dirty;
        }

        @Override protected int getLightValue(long pos) { return getStoredLevel(pos); }
        void settle() { markNewInconsistencies(null); }

        Long2ObjectOpenHashMap<DataLayer> updating() { return updatingSectionData.raw(); }
        Long2ObjectOpenHashMap<DataLayer> visible() { return visibleSectionData.raw(); }
        void setStatus(long sp, boolean empty) { updateSectionStatus(sp, empty); }
        void setLevel(long bp, int level) { setStoredLevel(bp, level); }
        DataLayer queued(long sp) { return queuedSections.get(sp); }
        void putQueued(long sp, DataLayer layer) { queuedSections.put(sp, layer); }

        void step(Random rng) {
            long sp = randomSection(rng);
            int a = rng.nextInt(100);
            if (a < 12) updateSectionStatus(sp, true);
            else if (a < 20) updateSectionStatus(sp, false);
            else if (a < 25) queueSectionData(sp, rng.nextBoolean() ? new DataLayer(rng.nextInt(16)) : null);
            else if (a < 29) retainData(SectionPos.getZeroNode(sp), rng.nextBoolean());
            else if (a < 34) {
                DataLayer layer = getDataLayerToWrite(sp);
                if (layer != null) layer.fill(rng.nextInt(16));
            } else if (a < 42) markNewInconsistencies(null);
            else if (storingLightForSection(sp)) {
                setStoredLevel(randomBlock(rng, sp), rng.nextInt(16));
            }
        }

        /** LayerLightSectionStorageCowMixin: HEAD publication and the substituted copy() in swapSectionMap. */
        void swap() {
            if (!changedSections.isEmpty() || !dirty.isEmpty()) {
                cow = updater.apply(cow, changedSections, dirty, null, updatingSectionData::getLayer, null,
                        Integer.MAX_VALUE);
                dirty.clear();
            }
            vanillaSwapped = !changedSections.isEmpty();
            swapSectionMap();
        }
    }

    private record Owned(long key, DataLayer layer, long print) {}

    private static long randomSection(Random rng) {
        return SectionPos.asLong(rng.nextInt(2 * RADIUS + 1) - RADIUS, MIN_Y + rng.nextInt(MAX_Y - MIN_Y + 1),
                rng.nextInt(2 * RADIUS + 1) - RADIUS);
    }

    private static long randomBlock(Random rng, long sp) {
        return BlockPos.asLong(SectionPos.sectionToBlockCoord(SectionPos.x(sp)) + rng.nextInt(16),
                SectionPos.sectionToBlockCoord(SectionPos.y(sp)) + rng.nextInt(16),
                SectionPos.sectionToBlockCoord(SectionPos.z(sp)) + rng.nextInt(16));
    }

    private static long print(DataLayer layer) {
        long h = layer.isDefinitelyHomogenous() ? 7 : 11;
        for (int y = 0; y < 16; y++)
            for (int z = 0; z < 16; z++)
                for (int x = 0; x < 16; x++) h = h * 31 + layer.get(x, y, z);
        return h;
    }

    private static List<Owned> own(Long2ObjectOpenHashMap<DataLayer> published) {
        var owned = new ArrayList<Owned>(published.size());
        for (var e : published.long2ObjectEntrySet()) owned.add(new Owned(e.getLongKey(), e.getValue(), print(e.getValue())));
        return owned;
    }

    // Every section the harness can touch, including initialized neighbors one section beyond the range.
    private static void sameAsMap(CowLightSectionSnapshot cow, Long2ObjectOpenHashMap<DataLayer> expected, String where) {
        check(cow.sectionCount() == expected.size(), where + ": section count " + cow.sectionCount() + " != " + expected.size());
        for (int x = -RADIUS - 1; x <= RADIUS + 1; x++)
            for (int z = -RADIUS - 1; z <= RADIUS + 1; z++)
                for (int y = MIN_Y - 1; y <= MAX_Y + 1; y++) {
                    long key = SectionPos.asLong(x, y, z);
                    check(cow.getLayer(key) == expected.get(key), where + ": layer identity at " + SectionPos.of(key));
                }
    }

    private static void unchanged(List<Owned> owned, CowLightSectionSnapshot cow, String where) {
        for (Owned o : owned) {
            if (cow != null) check(cow.getLayer(o.key) == o.layer, where + ": snapshot entry replaced at " + SectionPos.of(o.key));
            check(print(o.layer) == o.print, where + ": published layer mutated at " + SectionPos.of(o.key));
        }
    }

    private static void blockProtocol() {
        for (long seed = 1; seed <= 3; seed++) {
            BlockHarness s = new BlockHarness(new LongOpenHashSet());
            Random rng = new Random(0xC0FFEE00L + seed);
            CowLightSectionSnapshot previous = null;
            List<Owned> previousCow = List.of(), previousVanilla = List.of();
            int swaps = 0;
            for (int round = 0; round < 160; round++) {
                int ops = 1 + rng.nextInt(40);
                for (int i = 0; i < ops; i++) s.step(rng);
                if (rng.nextInt(3) != 0) s.settle();
                // Writers after publication must have copied first. Vanilla's own visible copy is the reference.
                unchanged(previousVanilla, null, "vanilla seed " + seed + " round " + round);
                unchanged(previousCow, previous, "cow seed " + seed + " round " + round);
                s.swap();
                if (s.vanillaSwapped) swaps++;
                sameAsMap(s.cow, s.updating(), "updating seed " + seed + " round " + round);
                sameAsMap(s.cow, s.visible(), "vanilla copy seed " + seed + " round " + round);
                previous = s.cow;
                previousCow = own(s.updating());
                previousVanilla = own(s.visible());
            }
            check(swaps > 40, "protocol exercised too few publications: " + swaps);
        }
    }

    private static void concurrentProtocol() throws Exception {
        BlockHarness s = new BlockHarness(new LongOpenHashSet());
        AtomicBoolean done = new AtomicBoolean();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicLong stableReads = new AtomicLong();
        Thread[] readers = new Thread[3];
        for (int r = 0; r < readers.length; r++) {
            long seed = 77L + r;
            readers[r] = Thread.ofPlatform().daemon().start(() -> {
                Random rng = new Random(seed);
                int[] first = new int[16];
                try {
                    while (!done.get()) {
                        CowLightSectionSnapshot snap = s.cow;
                        long key = randomSection(rng);
                        DataLayer layer = snap.getLayer(key);
                        if (layer == null) continue;
                        for (int i = 0; i < 16; i++) first[i] = layer.get(i, (i * 7) & 15, (i * 11) & 15);
                        Thread.onSpinWait();
                        for (int i = 0; i < 16; i++) {
                            if (layer.get(i, (i * 7) & 15, (i * 11) & 15) != first[i])
                                throw new AssertionError("published layer changed under a reader at " + SectionPos.of(key));
                        }
                        if (snap.getLayer(key) != layer) throw new AssertionError("snapshot entry changed");
                        stableReads.incrementAndGet();
                    }
                } catch (Throwable t) {
                    failure.compareAndSet(null, t);
                }
            });
        }
        Random rng = new Random(0xBADC0DEL);
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(1500);
        int rounds = 0;
        while (System.nanoTime() < deadline && failure.get() == null) {
            for (int i = 0; i < 64; i++) s.step(rng);
            s.settle();
            s.swap();
            rounds++;
        }
        done.set(true);
        for (Thread reader : readers) reader.join(5000);
        if (failure.get() != null) throw new AssertionError("concurrent reader failed", failure.get());
        check(rounds > 100 && stableReads.get() > 1000, "too little concurrency: " + rounds + " / " + stableReads.get());
    }

    static final class SkyHarness extends SkyLightSectionStorage {
        private static final Field TOPS, LOWEST;
        static {
            try {
                TOPS = SkyDataLayerStorageMap.class.getDeclaredField("topSections");
                LOWEST = SkyDataLayerStorageMap.class.getDeclaredField("currentLowestY");
                TOPS.setAccessible(true);
                LOWEST.setAccessible(true);
            } catch (ReflectiveOperationException e) {
                throw new ExceptionInInitializerError(e);
            }
        }

        private final LongOpenHashSet dirtyTops = new LongOpenHashSet();
        private final CowLightSectionSnapshot.Updater updater = new CowLightSectionSnapshot.Updater();
        CowLightSectionSnapshot cow = CowLightSectionSnapshot.empty(Integer.MAX_VALUE);

        SkyHarness() { super(NO_CHUNKS); }

        // SkyLightSectionStorageCowMixin marks at TAIL.
        @Override protected void onNodeAdded(long sp) { super.onNodeAdded(sp); dirtyTops.add(SectionPos.getZeroNode(sp)); }
        @Override protected void onNodeRemoved(long sp) { super.onNodeRemoved(sp); dirtyTops.add(SectionPos.getZeroNode(sp)); }

        void step(Random rng) {
            long sp = randomSection(rng);
            int a = rng.nextInt(100);
            if (a < 14) updateSectionStatus(sp, true);
            else if (a < 22) updateSectionStatus(sp, false);
            else if (a < 26) setLightEnabled(SectionPos.getZeroNode(sp), rng.nextBoolean());
            else if (a < 29) queueSectionData(sp, rng.nextBoolean() ? new DataLayer(rng.nextInt(16)) : null);
            else if (a < 32) retainData(SectionPos.getZeroNode(sp), rng.nextBoolean());
            else if (a < 36) {
                DataLayer layer = getDataLayerToWrite(sp);
                if (layer != null) layer.fill(rng.nextInt(16));
            } else if (a < 44) markNewInconsistencies(null);
            else if (storingLightForSection(sp)) setStoredLevel(randomBlock(rng, sp), rng.nextInt(16));
        }

        void swap() throws ReflectiveOperationException {
            // The dirty-section tracker is redundant here: vanilla adds every set/remove to changedSections.
            if (!changedSections.isEmpty() || !dirtyTops.isEmpty()) {
                cow = updater.apply(cow, changedSections, null, dirtyTops, updatingSectionData::getLayer,
                        (Long2IntOpenHashMap) TOPS.get(updatingSectionData), LOWEST.getInt(updatingSectionData));
                dirtyTops.clear();
            }
            swapSectionMap();
        }

        int vanillaVisible(long pos) { return getLightValue(pos, false); }
        void settle() { markNewInconsistencies(null); }
    }

    private static void skyParity() throws Exception {
        for (long seed = 1; seed <= 3; seed++) {
            SkyHarness s = new SkyHarness();
            Random rng = new Random(0x5C1E5L * seed);
            int compared = 0, dark = 0;
            for (int round = 0; round < 120; round++) {
                int ops = 1 + rng.nextInt(40);
                for (int i = 0; i < ops; i++) s.step(rng);
                if (rng.nextInt(3) != 0) s.settle();
                s.swap();
                for (int q = 0; q < 400; q++) {
                    long pos = BlockPos.asLong(rng.nextInt(16 * (2 * RADIUS + 3)) - 16 * (RADIUS + 1),
                            rng.nextInt(16 * (MAX_Y - MIN_Y + 5)) + 16 * (MIN_Y - 2),
                            rng.nextInt(16 * (2 * RADIUS + 3)) - 16 * (RADIUS + 1));
                    int expected = s.vanillaVisible(pos);
                    int actual = s.cow.getVisibleSkyLight(pos);
                    check(expected == actual, "sky seed " + seed + " round " + round + " at " + BlockPos.of(pos)
                            + ": vanilla " + expected + " cow " + actual);
                    compared++;
                    if (expected != 15) dark++;
                }
            }
            check(compared > 0 && dark > 100, "sky parity exercised too few stored values: " + dark);
        }
    }

    /**
     * Reproduces the vanilla retained-data quirk (Blocker a) and verifies that copying a still-published layer
     * before putting it into queuedSections prevents in-place mutation while keeping queuedSections and
     * updatingSectionData reference-identical.
     */
    private static void retainedRemoveReaddDoesNotAliasPublished() {
        long sp = SectionPos.asLong(0, 2, 0);
        long col = SectionPos.getZeroNode(sp);
        long bp = BlockPos.asLong(4, 36, 4);
        BlockHarness s = new BlockHarness(new LongOpenHashSet());
        s.setStatus(sp, false);
        s.settle();
        s.setLevel(bp, 11);
        s.swap();
        CowLightSectionSnapshot publishedSnap = s.cow;
        DataLayer publishedLayer = publishedSnap.getLayer(sp);
        check(publishedLayer != null && publishedLayer.get(4, 4, 4) == 11, "published initial level");

        // Enable retainData, remove section, settle, then mirror LayerLightSectionStorageCowMixin's defensive copy
        // before queuedSections stores the removed published layer.
        s.retainData(col, true);
        s.setStatus(sp, true);
        s.settle();
        DataLayer queued = s.queued(sp);
        check(queued != null, "vanilla moved removed layer to queuedSections");
        if (publishedSnap.getLayer(sp) == queued) {
            s.putQueued(sp, queued.copy());
        }

        // Re-add section and mutate BEFORE swapSectionMap().
        s.setStatus(sp, false);
        s.setLevel(bp, 3);
        check(publishedSnap.getLayer(sp) == publishedLayer, "snapshot reference unchanged");
        check(publishedLayer.get(4, 4, 4) == 11, "published layer MUST remain 11 after re-add write!");
        check(s.updating().get(sp).get(4, 4, 4) == 3, "updating layer updated to 3");
        // Verify vanilla's markNewInconsistencies reference-equality check keeps the edit (does not clobber with stale data).
        s.settle();
        check(s.updating().get(sp).get(4, 4, 4) == 3, "settle preserved new light value 3");
        s.swap();
        check(s.cow.getLayer(sp).get(4, 4, 4) == 3, "new snapshot published updated light value 3");
        check(publishedLayer.get(4, 4, 4) == 11, "old snapshot layer stayed immutable");
    }

    /** Verifies Blocker (b): third-party direct map/topSections reads and clone() reflect live COW snapshots. */
    private static void readOnlyProxyMapsReflectLiveSnapshot() {
        var holder = new CowDataLayerStorageMap() {
            volatile CowLightSectionSnapshot snap = CowLightSectionSnapshot.empty(Integer.MAX_VALUE);
            @Override public boolean fellesopt$canStartEmpty() { return true; }
            @Override public void fellesopt$attachDirtyTracker(LongSet dirtySections) {}
            @Override public void fellesopt$installReadOnlyProxy() {}
            @Override public void fellesopt$setCowSnapshot(CowLightSectionSnapshot s) { this.snap = s; }
            @Override public CowLightSectionSnapshot fellesopt$getCowSnapshot() { return this.snap; }
        };
        var layerProxy = new CowLightSectionSnapshot.ReadOnlyLayerMap(holder);
        var topProxy = new CowLightSectionSnapshot.ReadOnlyTopSectionsMap(holder);
        check(layerProxy.isEmpty() && layerProxy.size() == 0, "initially empty layer proxy");
        check(topProxy.isEmpty() && topProxy.size() == 0, "initially empty top proxy");

        long s1 = SectionPos.asLong(3, 1, -2);
        long s2 = SectionPos.asLong(3, 4, -2);
        long col = SectionPos.getZeroNode(s1);
        DataLayer d1 = new DataLayer(7);
        DataLayer d2 = new DataLayer(14);
        var updating = new Long2ObjectOpenHashMap<DataLayer>();
        updating.put(s1, d1);
        updating.put(s2, d2);
        var tops = new Long2IntOpenHashMap();
        tops.defaultReturnValue(-4);
        tops.put(col, 5);
        var changed = new LongOpenHashSet(new long[]{s1, s2});
        var dirtyTops = new LongOpenHashSet(new long[]{col});
        var updater = new CowLightSectionSnapshot.Updater();
        holder.fellesopt$setCowSnapshot(updater.apply(holder.snap, changed, null, dirtyTops, updating::get, tops, -4));

        check(layerProxy.size() == 2 && !layerProxy.isEmpty(), "live layerProxy size");
        check(layerProxy.containsKey(s1) && layerProxy.get(s1) == d1, "live layerProxy get s1");
        check(layerProxy.containsKey(s2) && layerProxy.get(s2) == d2, "live layerProxy get s2");
        Long2ObjectOpenHashMap<DataLayer> clonedLayers = layerProxy.clone();
        check(clonedLayers.size() == 2 && clonedLayers.get(s1) == d1 && clonedLayers.get(s2) == d2, "layerProxy clone()");
        check(topProxy.size() == 1 && topProxy.containsKey(col) && topProxy.get(col) == 5, "live topProxy");
        check(topProxy.defaultReturnValue() == -4, "live topProxy defaultReturnValue");
        Long2IntOpenHashMap clonedTops = topProxy.clone();
        check(clonedTops.size() == 1 && clonedTops.get(col) == 5 && clonedTops.defaultReturnValue() == -4, "topProxy clone()");
    }
}
