package dev.felle.optimizations.sim;

import static dev.felle.optimizations.TestSupport.check;

import dev.felle.optimizations.TestSupport;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.chunk.DataLayer;

public final class CowLightSectionSnapshotTest {
    public static void main(String[] args) {
        TestSupport t = new TestSupport("CowLightSectionSnapshot");

        t.test("only complete lighting owners may substitute publication", () -> {
            String game = "net.minecraft.world.level.lighting.";
            String mixin = "dev.felle.optimizations.mixin.server.cowlight.";
            String block = game + "BlockLightSectionStorage";
            String sky = game + "SkyLightSectionStorage";
            String blockData = block + "$BlockDataLayerStorageMap";
            String skyData = sky + "$SkyDataLayerStorageMap";
            String[] keys = {
                mixin + "LayerLightSectionStorageCowMixin@" + game + "LayerLightSectionStorage",
                mixin + "DataLayerStorageMapCowMixin@" + game + "DataLayerStorageMap",
                mixin + "LightEngineQueueCowMixin@" + game + "LightEngine",
                mixin + "SkyLightSectionStorageCowMixin@" + sky,
                mixin + "SkyDataLayerStorageMapAccessor@" + skyData
            };
            var decisions = new java.util.HashMap<String, String>();
            for (int mask = 0; mask < 32; mask++) {
                decisions.clear();
                for (int i = 0; i < keys.length; i++) {
                    if ((mask & (1 << i)) != 0) decisions.put(keys[i], "applied");
                }
                check(CowLightStorageHost.supports(false, block, blockData, decisions) == ((mask & 7) == 7),
                        "block-only owner " + mask);
                check(CowLightStorageHost.supports(true, sky, skyData, decisions) == (mask == 31),
                        "sky owner " + mask);
            }
            for (String key : keys) {
                for (String status : new String[]{"pending", "gated"}) {
                    decisions.put(key, status);
                    decisions.put(key + "Other", "applied");
                    check(!CowLightStorageHost.supports(true, sky, skyData, decisions), status + " " + key);
                }
                decisions.put(key, "applied");
            }
            check(!CowLightStorageHost.supports(false, sky, skyData, decisions), "wrong light type");
            check(!CowLightStorageHost.supports(true, sky + "Other", skyData, decisions), "foreign storage");
            check(!CowLightStorageHost.supports(false, block, blockData + "Other", decisions), "foreign data map");
        });

        t.test("exact parity with reference maps across inserts, updates, removals and negative coords", () -> {
            Long2ObjectOpenHashMap<DataLayer> refMap = new Long2ObjectOpenHashMap<>();
            Long2IntOpenHashMap refTop = new Long2IntOpenHashMap();
            int lowestY = Integer.MAX_VALUE;
            refTop.defaultReturnValue(lowestY);

            CowLightSectionSnapshot.Updater updater = new CowLightSectionSnapshot.Updater();
            CowLightSectionSnapshot snap = CowLightSectionSnapshot.empty(lowestY);

            Random rng = new Random(0xFE11E5L);
            LongOpenHashSet dirtySec = new LongOpenHashSet();
            LongOpenHashSet dirtyTop = new LongOpenHashSet();

            for (int batch = 0; batch < 120; batch++) {
                dirtySec.clear();
                dirtyTop.clear();
                CowLightSectionSnapshot prevSnap = snap;
                Long2ObjectOpenHashMap<DataLayer> prevRef = refMap.clone();

                int ops = 1 + rng.nextInt(40);
                for (int i = 0; i < ops; i++) {
                    int cx = rng.nextInt(33) - 16;
                    int cz = rng.nextInt(33) - 16;
                    int sy = rng.nextInt(28) - 6;
                    long sp = SectionPos.asLong(cx, sy, cz);
                    long colKey = SectionPos.getZeroNode(sp);

                    int action = rng.nextInt(10);
                    if (action < 6) {
                        DataLayer dl = new DataLayer((batch + i) & 15);
                        refMap.put(sp, dl);
                        dirtySec.add(sp);
                        if (sy < lowestY) {
                            lowestY = sy;
                            refTop.defaultReturnValue(lowestY);
                        }
                        if (!refTop.containsKey(colKey) || refTop.get(colKey) < sy + 1) {
                            refTop.put(colKey, sy + 1);
                            dirtyTop.add(colKey);
                        }
                    } else if (action < 9) {
                        refMap.remove(sp);
                        dirtySec.add(sp);
                        if (rng.nextBoolean()) {
                            refTop.remove(colKey);
                            dirtyTop.add(colKey);
                        }
                    } else {
                        refTop.put(colKey, sy + 2);
                        dirtyTop.add(colKey);
                    }
                }

                snap = updater.apply(prevSnap, null, dirtySec, dirtyTop, refMap::get, refTop, lowestY);

                for (var e : prevRef.long2ObjectEntrySet()) {
                    check(e.getValue() == prevSnap.getLayer(e.getLongKey()), "Previous snapshot mutated!");
                }

                check(lowestY == snap.currentLowestY(), "lowestY mismatch");
                check(refMap.size() == snap.sectionCount(), "sectionCount mismatch: expected " + refMap.size() + " got " + snap.sectionCount());
                for (var e : refMap.long2ObjectEntrySet()) {
                    check(e.getValue() == snap.getLayer(e.getLongKey()), "Missing/mismatched layer at " + e.getLongKey());
                }
                for (long sp : dirtySec) {
                    check(refMap.get(sp) == snap.getLayer(sp), "Dirty section mismatch at " + sp);
                }
                for (var e : refTop.long2IntEntrySet()) {
                    CowLightSectionSnapshot.ColumnEntry col = snap.getColumn(e.getLongKey());
                    check(col != null, "Missing column for topSection " + e.getLongKey());
                    check(col.hasTopSection, "hasTopSection false");
                    check(e.getIntValue() == col.topSectionY, "topSectionY mismatch");
                }
            }

            dirtySec.clear();
            dirtyTop.clear();
            dirtySec.addAll(refMap.keySet());
            dirtyTop.addAll(refTop.keySet());
            refMap.clear();
            refTop.clear();
            snap = updater.apply(snap, null, dirtySec, dirtyTop, refMap::get, refTop, lowestY);
            check(snap.columnCount() == 0, "columnCount should be 0 after full unload, got " + snap.columnCount());
            check(snap.sectionCount() == 0, "sectionCount should be 0 after full unload, got " + snap.sectionCount());
        });

        t.test("concurrent wait-free readers never observe torn column snapshots", () -> {
            Long2ObjectOpenHashMap<DataLayer> backing = new Long2ObjectOpenHashMap<>();
            Long2IntOpenHashMap top = new Long2IntOpenHashMap();
            top.defaultReturnValue(-4);

            CowLightSectionSnapshot.Updater updater = new CowLightSectionSnapshot.Updater();
            AtomicReference<CowLightSectionSnapshot> published = new AtomicReference<>(CowLightSectionSnapshot.empty(-4));
            AtomicBoolean done = new AtomicBoolean(false);
            AtomicReference<Throwable> failure = new AtomicReference<>();

            int readerCount = 4;
            ExecutorService pool = Executors.newFixedThreadPool(readerCount);
            CountDownLatch started = new CountDownLatch(readerCount);

            for (int r = 0; r < readerCount; r++) {
                final int readerId = r;
                pool.submit(() -> {
                    started.countDown();
                    Random rng = new Random(1000L + readerId);
                    try {
                        while (!done.get()) {
                            CowLightSectionSnapshot snap = published.get();
                            int cx = rng.nextInt(32) - 16;
                            int cz = rng.nextInt(32) - 16;
                            long colKey = SectionPos.asLong(cx, 0, cz);
                            CowLightSectionSnapshot.ColumnEntry col = snap.getColumn(colKey);
                            if (col != null) {
                                int y0 = col.minY;
                                DataLayer l0 = col.getSection(y0);
                                DataLayer l1 = col.getSection(y0 + 1);
                                if (l0 != null && l1 != null) {
                                    int v0 = l0.get(0, 0, 0);
                                    int v1 = l1.get(0, 0, 0);
                                    if (v0 != v1) {
                                        throw new AssertionError("Torn column snapshot! v0=" + v0 + " v1=" + v1);
                                    }
                                }
                            }
                        }
                    } catch (Throwable ex) {
                        failure.compareAndSet(null, ex);
                    }
                });
            }

            check(started.await(5, TimeUnit.SECONDS), "readers started");

            Random writerRng = new Random(42L);
            LongOpenHashSet dirty = new LongOpenHashSet();
            LongOpenHashSet dirtyTop = new LongOpenHashSet();
            for (int iter = 0; iter < 400; iter++) {
                dirty.clear();
                dirtyTop.clear();
                int val = (iter % 15) + 1;
                for (int k = 0; k < 8; k++) {
                    int cx = writerRng.nextInt(32) - 16;
                    int cz = writerRng.nextInt(32) - 16;
                    long sp0 = SectionPos.asLong(cx, 0, cz);
                    long sp1 = SectionPos.asLong(cx, 1, cz);
                    backing.put(sp0, new DataLayer(val));
                    backing.put(sp1, new DataLayer(val));
                    dirty.add(sp0);
                    dirty.add(sp1);
                    long colKey = SectionPos.getZeroNode(sp0);
                    top.put(colKey, 2);
                    dirtyTop.add(colKey);
                }
                CowLightSectionSnapshot next = updater.apply(published.get(), dirty, null, dirtyTop, backing::get, top, -4);
                published.set(next);
            }

            done.set(true);
            pool.shutdown();
            check(pool.awaitTermination(5, TimeUnit.SECONDS), "readers terminated");
            if (failure.get() != null) {
                throw new AssertionError("Concurrent reader failed", failure.get());
            }
        });

        t.test("NoShrinkLongArrayFIFOQueue preserves exact FIFO order and bounds max retained capacity", () -> {
            NoShrinkLongArrayFIFOQueue q = new NoShrinkLongArrayFIFOQueue(16);
            for (int round = 0; round < 5; round++) {
                for (long i = 0; i < 4096; i++) {
                    q.enqueue(round * 100_000L + i);
                }
                check(q.size() == 4096, "size 4096");
                for (long i = 0; i < 4096; i++) {
                    long v = q.dequeueLong();
                    check(v == round * 100_000L + i, "FIFO order mismatch");
                }
                check(q.isEmpty(), "queue empty");
                check(q.capacity() >= 4096 && q.capacity() <= NoShrinkLongArrayFIFOQueue.MAX_RETAINED_CAPACITY,
                    "capacity retained without shrinking to 4: " + q.capacity());
            }
            // Extreme spike beyond MAX_RETAINED_CAPACITY resets on drain
            for (long i = 0; i < 40_000; i++) q.enqueue(i);
            check(q.capacity() > NoShrinkLongArrayFIFOQueue.MAX_RETAINED_CAPACITY, "expanded past cap");
            for (long i = 0; i < 40_000; i++) check(q.dequeueLong() == i, "spike FIFO order");
            check(q.capacity() == NoShrinkLongArrayFIFOQueue.MAX_RETAINED_CAPACITY,
                "bounded back to MAX_RETAINED_CAPACITY on drain: " + q.capacity());
        });

        CowLightLifetimeTest.add(t);
        CowLightStorageDifferentialTest.add(t);
        t.finish();
    }
}
