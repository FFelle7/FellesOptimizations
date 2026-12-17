package dev.felle.optimizations.sim;

import static dev.felle.optimizations.TestSupport.check;

import dev.felle.optimizations.TestSupport;
import it.unimi.dsi.fastutil.HashCommon;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.NoSuchElementException;
import java.util.Random;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.chunk.DataLayer;

/** Covers reloaded coordinates, held generations, and the complete two-ended fastutil queue contract. */
final class CowLightLifetimeTest {
    static void add(TestSupport t) {
        t.test("dirty overlap, failed publication, metadata-only change and reload", CowLightLifetimeTest::reload);
        t.test("sparse storage accounting and full unload", CowLightLifetimeTest::retention);
        t.test("sky brightness at sparse boundaries and metadata changes", CowLightLifetimeTest::sky);
        t.test("partial unload while older generations are held", CowLightLifetimeTest::partialUnload);
        t.test("successful and failed publication release oversized scratch", CowLightLifetimeTest::scratch);
        t.test("concurrent colliding column readers with held generations", CowLightLifetimeTest::readers);
        t.test("two-ended queue against fastutil under random wraps and trims", CowLightLifetimeTest::queue);
        t.test("both drain directions and explicit clear release high-water storage", CowLightLifetimeTest::spike);
    }

    private static void reload() {
        var updater = new CowLightSectionSnapshot.Updater();
        var empty = CowLightSectionSnapshot.empty(-4);
        long key = SectionPos.asLong(-512, -7, 149);
        long column = SectionPos.getZeroNode(key);
        var sections = LongOpenHashSet.of(key);
        var cols = LongOpenHashSet.of(column);
        var top = new Long2IntOpenHashMap();
        top.put(column, 3);
        var old = new DataLayer(5);
        long dirty = CowLightSectionSnapshot.totalDirtySections();
        var reads = new LongOpenHashSet();
        var first = updater.apply(empty, sections, sections, cols, k -> {
            check(k == key && reads.add(k), "duplicate or unexpected light lookup");
            return old;
        }, top, -7);
        check(reads.equals(sections), "missing dirty layer");
        check(CowLightSectionSnapshot.totalDirtySections() == dirty + 1, "overlap counted twice");
        check(first.getLayer(key) == old && first.getColumn(column).topSectionY == 3, "insert");
        check(updater.apply(first, null, null, null, k -> null, top, -7) == first, "empty update");
        var lower = updater.apply(first, null, null, null, k -> null, top, -11);
        check(lower.currentLowestY() == -11 && first.currentLowestY() == -7, "lowest-only change");
        top.put(column, 20);
        var meta = updater.apply(lower, null, null, cols, k -> { throw new AssertionError("layer lookup"); }, top, -11);
        check(meta.getColumn(column).topSectionY == 20 && meta.getLayer(key) == old, "metadata only");
        check(first.getColumn(column).topSectionY == 3, "metadata leaked");
        var error = new IllegalStateException("test");
        long other = SectionPos.asLong(-512, -6, 149);
        reads.clear();
        try {
            updater.apply(meta, sections, LongOpenHashSet.of(other), null, k -> {
                if (reads.add(k) && reads.size() == 1) return new DataLayer(12);
                throw error;
            }, top, -11);
            throw new AssertionError("lookup error lost");
        } catch (IllegalStateException ex) {
            check(ex == error && reads.size() == 2, "failure during partial update");
            check(meta.getLayer(key) == old && meta.getLayer(other) == null, "failure mutated publication");
        }
        var absent = updater.apply(meta, null, sections, null, k -> null, top, -11);
        check(absent.getLayer(key) == null && absent.getColumn(column).hasTopSection, "metadata-only column");
        top.remove(column);
        var retired = updater.apply(absent, null, null, cols, k -> null, top, -11);
        check(retired.getColumn(column) == null && retired.sectionCount() == 0, "metadata expiry");
        var copy = old.copy();
        copy.set(6, 8, 2, 14);
        var next = updater.apply(retired, sections, null, null, k -> copy, null, -11);
        check(next.getLayer(key).get(6, 8, 2) == 14 && first.getLayer(key).get(6, 8, 2) == 5,
              "same coordinates reused a stale generation");
        check(retired.getLayer(key) == null && first.getLayer(key) == old, "retired view changed");
    }

    private static void retention() {
        var updater = new CowLightSectionSnapshot.Updater();
        var empty = CowLightSectionSnapshot.empty(-100);
        var dirty = LongOpenHashSet.of(SectionPos.asLong(0, -100, 0), SectionPos.asLong(0, 100, 0));
        var materialized = updater.apply(empty, dirty, null, null, k -> new DataLayer(new byte[DataLayer.SIZE]), null, -100);
        long bytes = materialized.estimatedRetainedBytes() - empty.estimatedRetainedBytes();
        check(bytes >= 2L * DataLayer.SIZE + 201 * 4L, "omitted nibble data or holes in sparse array " + bytes);
        var uniform = new DataLayer(7);
        var shrunk = updater.apply(materialized, dirty, null, null, k -> SectionPos.y(k) > 0 ? uniform : null, null, -100);
        check(shrunk.estimatedRetainedBytes() < materialized.estimatedRetainedBytes(), "no shrink after partial removal");
        check(uniform.isDefinitelyHomogenous(), "estimator materialized uniform layer");
        var retired = updater.apply(shrunk, dirty, null, null, k -> null, null, -100);
        check(retired.estimatedRetainedBytes() == empty.estimatedRetainedBytes(), "empty snapshot retains old groups");

        // Exercise both the owner's short scratch and an unusually tall column.
        for (int height : new int[] {26, 72}) {
            var changed = new LongOpenHashSet();
            var backing = new Long2ObjectOpenHashMap<DataLayer>();
            for (int y = -8; y < height - 8; y++) {
                long section = SectionPos.asLong(-37, y, 15);
                changed.add(section);
                if (y % 3 != 0) backing.put(section, new DataLayer(y & 15));
            }
            var removals = LongOpenHashSet.of(SectionPos.asLong(-37, 4000, 15), SectionPos.asLong(-37, -8, 15));
            var seen = new LongOpenHashSet();
            var current = updater.apply(empty, changed, removals, null, k -> {
                check(seen.add(k), "second lookup for dirty layer");
                return backing.get(k);
            }, null, -8);
            changed.addAll(removals);
            check(seen.equals(changed) && current.sectionCount() == backing.size(), "incomplete update");
            check(current.getColumn(SectionPos.asLong(-37, 0, 15)).sections.length <= height, "unnecessary span");
            for (long section : changed) check(current.getLayer(section) == backing.get(section), "wrong layer");
        }
    }

    private static void sky() {
        var updater = new CowLightSectionSnapshot.Updater();
        var visible = CowLightSectionSnapshot.empty(-8);
        long column = SectionPos.asLong(-3, 0, 7);
        var data = new Long2ObjectOpenHashMap<DataLayer>();
        var tops = new Long2IntOpenHashMap();
        tops.defaultReturnValue(-8);
        var random = new Random(0x5C01L);
        for (int epoch = 0; epoch < 80; epoch++) {
            var dirty = new LongOpenHashSet();
            if (epoch % 4 != 3) {
                for (int section = -8; section < 10; section++) {
                    long key = SectionPos.asLong(-3, section, 7);
                    dirty.add(key);
                    if (random.nextInt(4) == 0) {
                        byte[] bytes = new byte[DataLayer.SIZE];
                        random.nextBytes(bytes);
                        data.put(key, new DataLayer(bytes));
                    } else data.remove(key);
                }
            }
            if (epoch % 7 == 0) tops.remove(column);
            else tops.put(column, random.nextInt(19) - 8);
            visible = updater.apply(visible, dirty, null, LongOpenHashSet.of(column), data::get, tops, -8);
            for (int y = -160; y < 176; y++) {
                int x = random.nextInt(16), z = random.nextInt(16);
                int expected = 15;
                // Independent map-based reference. A gap samples local Y=0, even below zero.
                int top = tops.get(column);
                if (top != -8) {
                    for (int sy = y >> 4; sy < top; sy++) {
                        var layer = data.get(SectionPos.asLong(-3, sy, 7));
                        if (layer == null) continue;
                        expected = layer.get(x, sy == (y >> 4) ? y & 15 : 0, z);
                        break;
                    }
                }
                long pos = BlockPos.asLong(-48 + x, y, 112 + z);
                check(visible.getVisibleSkyLight(pos) == expected, "sky mismatch at " + pos + " epoch " + epoch);
                check(visible.getVisibleSkyLight(BlockPos.asLong(-32 + x, y, 112 + z)) == 15, "missing column");
            }
        }
    }

    private static void partialUnload() {
        var updater = new CowLightSectionSnapshot.Updater();
        var empty = CowLightSectionSnapshot.empty(0);
        var constant = new DataLayer(9);
        var baseline = updater.apply(empty, LongOpenHashSet.of(0L), null, null, k -> constant, null, 0);
        var current = baseline;
        var extra = new LongOpenHashSet();
        for (int i = 1; i <= 1024; i++) extra.add(SectionPos.asLong(-i, 0, i));
        long sample = SectionPos.asLong(-1, 0, 1);
        for (int epoch = 0; epoch < 64; epoch++) {
            var layer = new DataLayer(epoch & 15);
            var held = updater.apply(current, extra, null, null, k -> layer, null, 0);
            check(held.getLayer(sample) == layer, "missing published layer");
            current = updater.apply(held, null, extra, null, k -> null, null, 0);
            check(current.getLayer(0L) == constant && current.getLayer(sample) == null, "partial unload");
            check(current.estimatedRetainedBytes() == baseline.estimatedRetainedBytes(), "empty leaf groups retained");
            check(held.getLayer(sample) == layer && held.sectionCount() == 1025, "older generation modified");
        }
    }

    private static void scratch() throws Exception {
        var updater = new CowLightSectionSnapshot.Updater();
        var empty = CowLightSectionSnapshot.empty(0);
        var dirty = new LongOpenHashSet();
        for (int y = 0; y < 1024; y++) dirty.add(SectionPos.asLong(0, y, 0));
        updater.apply(empty, dirty, null, null, k -> null, null, 0);
        var pool = updater.getClass().getDeclaredField("freeLists");
        pool.setAccessible(true);
        for (Object item : (ArrayList<?>) pool.get(updater)) {
            check(((LongArrayList) item).elements().length <= 128, "oversized column list recycled");
        }
        var table = updater.getClass().getDeclaredField("dirtyByColumn");
        table.setAccessible(true);
        dirty.clear();
        for (int i = 0; i < 8192; i++) dirty.add(SectionPos.asLong(i, 0, 0));
        var original = table.get(updater);
        updater.apply(empty, dirty, null, null, k -> null, null, 0);
        var cleared = table.get(updater);
        check(original != cleared, "oversized scratch table retained after success");
        var failure = new IllegalStateException("lookup");
        long swaps = CowLightSectionSnapshot.totalSwaps();
        try {
            updater.apply(empty, dirty, null, null, k -> { throw failure; }, null, 0);
            throw new AssertionError("lookup error lost");
        } catch (IllegalStateException ex) {
            check(ex == failure, "exception replaced");
        }
        check(cleared != table.get(updater) && ((Long2ObjectOpenHashMap<?>) table.get(updater)).isEmpty(),
            "oversized scratch table retained after failure");
        check(CowLightSectionSnapshot.totalSwaps() == swaps, "failed publication counted");
        var layer = new DataLayer(2);
        var recovered = updater.apply(empty, LongOpenHashSet.of(0L), null, null, k -> layer, null, 0);
        check(recovered.sectionCount() == 1 && recovered.getLayer(0L) == layer, "scratch not reusable");
    }

    private static final int COLUMNS = 10;

    private static void verify(CowLightSectionSnapshot snap, long[] keys, int epoch, int offset) {
        check(snap.currentLowestY() == -epoch, "wrong generation root");
        int present = 0;
        for (int step = 0; step < COLUMNS; step++) {
            int i = (step + offset) % COLUMNS;
            long key = keys[i];
            var column = snap.getColumn(key);
            long below = BlockPos.asLong(SectionPos.x(key) << 4, -1, SectionPos.z(key) << 4);
            check(snap.getVisibleSkyLight(below) == ((epoch + i) % 4 == 0 ? 15 : epoch & 15),
                "sky read from a different generation");
            if ((epoch + i) % 4 == 0) {
                check(column == null && snap.getLayer(key) == null, "removed column reappeared");
            } else {
                present++;
                check(column != null && column.colKey == key && column.hasTopSection
                      && column.topSectionY == epoch + i, "stale or torn metadata");
                var layer = snap.getLayer(key);
                check(layer == column.getSection(0) && layer.get(0, 0, 0) == (epoch & 15)
                      && layer.get(1, 0, 0) == (epoch >>> 4) && layer.get(2, 0, 0) == i, "torn data layer");
            }
        }
        check(snap.columnCount() == present && snap.sectionCount() == present, "collision chain size");
    }

    private static void readers() throws Exception {
        long[] keys = new long[COLUMNS];
        int found = 0;
        for (int x = 0; x < 1_000_000 && found < keys.length; x++) {
            long p = SectionPos.asLong(x, 0, -x);
            if ((HashCommon.mix(p) & 8191L) == 0) keys[found++] = p;
        }
        check(found == COLUMNS, "missing colliding keys");
        var updater = new CowLightSectionSnapshot.Updater();
        var data = new Long2ObjectOpenHashMap<DataLayer>();
        var top = new Long2IntOpenHashMap();
        var dirty = new LongOpenHashSet(keys);
        var published = new AtomicReference<>(CowLightSectionSnapshot.empty(0));
        final int count = 16, epochs = 128;
        var start = new CyclicBarrier(count + 1);
        var finished = new CyclicBarrier(count + 1);
        var pool = Executors.newFixedThreadPool(count);
        var results = new ArrayList<Future<?>>();
        try {
            for (int reader = 0; reader < count; reader++) {
                final int id = reader;
                results.add(pool.submit(() -> {
                    CowLightSectionSnapshot held = null;
                    for (int epoch = 1; epoch <= epochs; epoch++) {
                        start.await(10, TimeUnit.SECONDS);
                        var current = published.get();
                        verify(current, keys, epoch, id);
                        if (held != null) verify(held, keys, epoch - 1, id + 3);
                        held = current;
                        finished.await(10, TimeUnit.SECONDS);
                    }
                    return null;
                }));
            }
            for (int epoch = 1; epoch <= epochs; epoch++) {
                data.clear();
                top.clear();
                for (int i = 0; i < COLUMNS; i++) {
                    if ((epoch + i) % 4 == 0) continue;
                    DataLayer value = new DataLayer();
                    value.set(0, 0, 0, epoch & 15);
                    value.set(1, 0, 0, epoch >>> 4);
                    value.set(2, 0, 0, i);
                    data.put(keys[i], value);
                    top.put(keys[i], epoch + i);
                }
                published.set(updater.apply(published.get(), dirty, dirty, dirty, data::get, top, -epoch));
                start.await(10, TimeUnit.SECONDS);
                finished.await(10, TimeUnit.SECONDS);
            }
            for (var result : results) result.get(10, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
            check(pool.awaitTermination(10, TimeUnit.SECONDS), "readers did not terminate");
        }
    }

    private static void queue() {
        var ref = new LongArrayFIFOQueue(4);
        var q = new NoShrinkLongArrayFIFOQueue(4);
        Random rng = new Random(0x43C0FFEE);
        for (int i = 0; i < 100_000; i++) {
            int op = rng.nextInt(32);
            long value = rng.nextLong();
            if (op < 9) { ref.enqueue(value); q.enqueue(value); }
            else if (op < 17) { ref.enqueueFirst(value); q.enqueueFirst(value); }
            else if (op == 31 && i % 23 == 0) { ref.clear(); q.clear(); }
            else if (op == 30 && i % 19 == 0) { ref.trim(); q.trim(); }
            else if (!ref.isEmpty()) {
                if ((op & 1) == 0) check(ref.dequeueLong() == q.dequeueLong(), "head mismatch");
                else check(ref.dequeueLastLong() == q.dequeueLastLong(), "tail mismatch");
            }
            check(q.size() == ref.size() && q.isEmpty() == ref.isEmpty(), "size mismatch");
            if (!q.isEmpty()) check(q.firstLong() == ref.firstLong() && q.lastLong() == ref.lastLong(), "peek mismatch");
            if ((i & 127) == 0) check(Arrays.equals(ref.toArray(), q.toArray()), "contents mismatch");
        }
        q.clear();
        try { q.dequeueLong(); throw new AssertionError("empty head"); } catch (NoSuchElementException expected) {}
        try { q.dequeueLastLong(); throw new AssertionError("empty tail"); } catch (NoSuchElementException expected) {}
    }

    private static void spike() {
        int cap = NoShrinkLongArrayFIFOQueue.MAX_RETAINED_CAPACITY;
        var q = new NoShrinkLongArrayFIFOQueue(4);
        for (int mode = 0; mode < 3; mode++) {
            for (long i = 0; i < 2 * cap; i++) q.enqueueFirst(i);
            int peak = q.capacity();
            check(peak > cap, "spike did not grow");
            if (mode == 2) q.clear();
            else for (int j = 0; j < 2 * cap; j++) {
                check(q.capacity() == peak, "shrank before final drain");
                if (mode == 0) check(q.dequeueLong() == 2L * cap - 1 - j, "head order");
                else check(q.dequeueLastLong() == j, "tail order");
            }
            check(q.isEmpty() && q.capacity() <= cap, "excess retained after drain mode " + mode + " capacity " + q.capacity());
            q.enqueue(123);
            check(q.dequeueLong() == 123, "queue unusable after drain");
        }
    }
}
