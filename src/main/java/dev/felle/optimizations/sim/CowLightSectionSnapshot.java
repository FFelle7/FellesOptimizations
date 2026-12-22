package dev.felle.optimizations.sim;

import it.unimi.dsi.fastutil.HashCommon;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.Arrays;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.LongFunction;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.chunk.DataLayer;

/**
 * Immutable, wait-free, chunk-column structural-sharing copy-on-write snapshot for
 * {@code LayerLightSectionStorage.visibleSectionData}.
 *
 * <p>Replaces full-map {@code Long2ObjectOpenHashMap.clone()} and {@code Long2IntOpenHashMap.clone()} in
 * {@code LayerLightSectionStorage.swapSectionMap()} (~1.6 MiB per swap at RD=32) with batched 64x128 path-copying
 * over chunk columns (~0.7-4 KiB per swap).
 *
 * <p>Every published {@code CowLightSectionSnapshot}, its {@code root} array, level-1 {@code ColumnEntry[]} arrays,
 * {@code ColumnEntry} nodes, and {@code DataLayer[]} arrays are deeply immutable after publication. Readers perform
 * lock-free, allocation-free lookups with a single volatile snapshot read.
 */
public final class CowLightSectionSnapshot {
    private static final int ROOT_SIZE = 64;
    private static final int LEAF_SIZE = 128;
    private static final int ROOT_MASK = ROOT_SIZE - 1;
    private static final int LEAF_MASK = LEAF_SIZE - 1;
    private static final int RECENT_THREAD_SLOTS = 8;
    private static final int RECENT_SLOT_SHIFT = 4; // 16 object refs (64 bytes) per slot to avoid false sharing.

    private static final DataLayer[] EMPTY_SECTIONS = new DataLayer[0];
    private static final ColumnEntry[][] EMPTY_ROOT = new ColumnEntry[ROOT_SIZE][];

    private static final LongAdder TOTAL_SWAPS = new LongAdder();
    private static final LongAdder TOTAL_DIRTY_SECTIONS = new LongAdder();
    private static final LongAdder TOTAL_DIRTY_COLUMNS = new LongAdder();
    private static final LongAdder TOTAL_GROUPS_COPIED = new LongAdder();
    private static final LongAdder TOTAL_RETAINED_COPIES = new LongAdder();

    private final ColumnEntry[][] root;
    private final ColumnEntry[] recentByThread = new ColumnEntry[RECENT_THREAD_SLOTS << RECENT_SLOT_SHIFT];
    private final int currentLowestY;
    private final int columnCount;
    private final int sectionCount;

    private CowLightSectionSnapshot(ColumnEntry[][] root, int currentLowestY, int columnCount, int sectionCount) {
        this.root = root;
        this.currentLowestY = currentLowestY;
        this.columnCount = columnCount;
        this.sectionCount = sectionCount;
    }

    public static CowLightSectionSnapshot empty(int initialLowestY) {
        return new CowLightSectionSnapshot(EMPTY_ROOT, initialLowestY, 0, 0);
    }

    public int currentLowestY() {
        return currentLowestY;
    }

    public int columnCount() {
        return columnCount;
    }

    public int sectionCount() {
        return sectionCount;
    }

    /** Diagnostic traversal. Assumes compressed references and charges each reachable section separately.
     * Sharing across snapshots or multiple positions makes this an estimate, never a unique heap measurement. */
    public long estimatedRetainedBytes() {
        long bytes = 32L + arrayBytes(root.length) + arrayBytes(recentByThread.length);
        for (ColumnEntry[] group : root) {
            if (group == null) continue;
            bytes += arrayBytes(group.length);
            for (ColumnEntry head : group) {
                for (ColumnEntry col = head; col != null; col = col.next) {
                    bytes += 40L + arrayBytes(col.sections.length);
                    for (DataLayer layer : col.sections) {
                        if (layer == null) continue;
                        bytes += 24L;
                        // Calling getData() would allocate the backing bytes on uniform layers.
                        if (!layer.isDefinitelyHomogenous()) bytes += 16L + DataLayer.SIZE;
                    }
                }
            }
        }
        return bytes;
    }

    private static long arrayBytes(int length) {
        return (16L + length * 4L + 7L) & ~7L;
    }

    public static long totalSwaps() {
        return TOTAL_SWAPS.sum();
    }

    public static long totalDirtySections() {
        return TOTAL_DIRTY_SECTIONS.sum();
    }

    public static long totalDirtyColumns() {
        return TOTAL_DIRTY_COLUMNS.sum();
    }

    public static long totalGroupsCopied() {
        return TOTAL_GROUPS_COPIED.sum();
    }

    public static void recordRetainedCopy() {
        TOTAL_RETAINED_COPIES.increment();
    }

    public static long totalRetainedCopies() {
        return TOTAL_RETAINED_COPIES.sum();
    }

    public int getTopSectionY(long colKey) {
        ColumnEntry col = getColumn(colKey);
        return (col != null && col.hasTopSection) ? col.topSectionY : currentLowestY;
    }

    public boolean hasTopSection(long colKey) {
        ColumnEntry col = getColumn(colKey);
        return col != null && col.hasTopSection;
    }

    public int topSectionCount() {
        int count = 0;
        for (ColumnEntry[] group : root) {
            if (group == null) continue;
            for (ColumnEntry head : group) {
                for (ColumnEntry col = head; col != null; col = col.next) {
                    if (col.hasTopSection) count++;
                }
            }
        }
        return count;
    }

    public Long2ObjectOpenHashMap<DataLayer> toLayerMap() {
        Long2ObjectOpenHashMap<DataLayer> out = new Long2ObjectOpenHashMap<>(Math.max(16, sectionCount));
        for (ColumnEntry[] group : root) {
            if (group == null) continue;
            for (ColumnEntry head : group) {
                for (ColumnEntry col = head; col != null; col = col.next) {
                    int cx = SectionPos.x(col.colKey);
                    int cz = SectionPos.z(col.colKey);
                    for (int i = 0; i < col.sections.length; i++) {
                        DataLayer layer = col.sections[i];
                        if (layer != null) {
                            out.put(SectionPos.asLong(cx, col.minY + i, cz), layer);
                        }
                    }
                }
            }
        }
        return out;
    }

    public Long2IntOpenHashMap toTopSectionsMap() {
        Long2IntOpenHashMap out = new Long2IntOpenHashMap(Math.max(16, columnCount));
        out.defaultReturnValue(currentLowestY);
        for (ColumnEntry[] group : root) {
            if (group == null) continue;
            for (ColumnEntry head : group) {
                for (ColumnEntry col = head; col != null; col = col.next) {
                    if (col.hasTopSection) out.put(col.colKey, col.topSectionY);
                }
            }
        }
        return out;
    }

    /**
     * Zero-hot-path-cost read-only proxy for {@code DataLayerStorageMap.map} so third-party mods that read
     * {@code visibleSectionData.map} or call {@code visibleSectionData.copy()} observe live COW snapshot data.
     */
    public static final class ReadOnlyLayerMap extends Long2ObjectOpenHashMap<DataLayer> {
        private final CowDataLayerStorageMap host;

        public ReadOnlyLayerMap(CowDataLayerStorageMap host) {
            super(0);
            this.host = host;
        }

        private CowLightSectionSnapshot snap() {
            return host.fellesopt$getCowSnapshot();
        }

        @Override public DataLayer get(long k) {
            CowLightSectionSnapshot s = snap();
            return s != null ? s.getLayer(k) : null;
        }

        @Override public boolean containsKey(long k) {
            CowLightSectionSnapshot s = snap();
            return s != null && s.getLayer(k) != null;
        }

        @Override public int size() {
            CowLightSectionSnapshot s = snap();
            return s != null ? s.sectionCount() : 0;
        }

        @Override public boolean isEmpty() {
            return size() == 0;
        }

        @Override public DataLayer getOrDefault(long k, DataLayer fallback) {
            DataLayer value = get(k);
            return value == null ? fallback : value;
        }

        // The inherited backing table is intentionally empty. Bulk reads need one stable snapshot.
        @Override public boolean containsValue(Object value) {
            return clone().containsValue(value);
        }

        @Override public int hashCode() {
            return clone().hashCode();
        }

        @Override public Long2ObjectOpenHashMap<DataLayer> clone() {
            CowLightSectionSnapshot s = snap();
            return s != null ? s.toLayerMap() : new Long2ObjectOpenHashMap<>();
        }

        @Override public FastEntrySet<DataLayer> long2ObjectEntrySet() {
            return clone().long2ObjectEntrySet();
        }

        @Override public it.unimi.dsi.fastutil.longs.LongSet keySet() {
            return clone().keySet();
        }

        @Override public it.unimi.dsi.fastutil.objects.ObjectCollection<DataLayer> values() {
            return clone().values();
        }
    }

    /** Zero-hot-path-cost read-only proxy for {@code SkyDataLayerStorageMap.topSections}. */
    public static final class ReadOnlyTopSectionsMap extends Long2IntOpenHashMap {
        private final CowDataLayerStorageMap host;

        public ReadOnlyTopSectionsMap(CowDataLayerStorageMap host) {
            super(0);
            this.host = host;
        }

        private CowLightSectionSnapshot snap() {
            return host.fellesopt$getCowSnapshot();
        }

        @Override public int defaultReturnValue() {
            CowLightSectionSnapshot s = snap();
            return s != null ? s.currentLowestY() : super.defaultReturnValue();
        }

        @Override public int get(long k) {
            CowLightSectionSnapshot s = snap();
            return s != null ? s.getTopSectionY(k) : super.defaultReturnValue();
        }

        @Override public boolean containsKey(long k) {
            CowLightSectionSnapshot s = snap();
            return s != null && s.hasTopSection(k);
        }

        @Override public int size() {
            CowLightSectionSnapshot s = snap();
            return s != null ? s.topSectionCount() : 0;
        }

        @Override public boolean isEmpty() {
            return size() == 0;
        }

        @Override public int getOrDefault(long k, int fallback) {
            CowLightSectionSnapshot s = snap();
            return s != null && s.hasTopSection(k) ? s.getTopSectionY(k) : fallback;
        }

        @Override public boolean containsValue(int value) {
            return clone().containsValue(value);
        }

        @Override public int hashCode() {
            return clone().hashCode();
        }

        @Override public Long2IntOpenHashMap clone() {
            CowLightSectionSnapshot s = snap();
            return s != null ? s.toTopSectionsMap() : new Long2IntOpenHashMap();
        }

        @Override public FastEntrySet long2IntEntrySet() {
            return clone().long2IntEntrySet();
        }

        @Override public it.unimi.dsi.fastutil.longs.LongSet keySet() {
            return clone().keySet();
        }

        @Override public it.unimi.dsi.fastutil.ints.IntCollection values() {
            return clone().values();
        }
    }

    public ColumnEntry getColumn(long colKey) {
        int slot = ((int) Thread.currentThread().threadId() & (RECENT_THREAD_SLOTS - 1)) << RECENT_SLOT_SHIFT;
        ColumnEntry cached = recentByThread[slot];
        if (cached != null && cached.colKey == colKey) {
            return cached;
        }
        long h = HashCommon.mix(colKey);
        ColumnEntry[] group = root[(int) h & ROOT_MASK];
        if (group == null) return null;
        ColumnEntry e = group[(int) (h >>> 6) & LEAF_MASK];
        while (e != null) {
            if (e.colKey == colKey) {
                recentByThread[slot] = e;
                return e;
            }
            e = e.next;
        }
        return null;
    }

    public DataLayer getLayer(long sectionPos) {
        long colKey = SectionPos.getZeroNode(sectionPos);
        ColumnEntry col = getColumn(colKey);
        return col != null ? col.getSection(SectionPos.y(sectionPos)) : null;
    }

    /** Visible (uncached) sky only. Missing sections inherit the bottom slice of the next layer above. */
    public int getVisibleSkyLight(long blockPos) {
        long section = SectionPos.blockToSection(blockPos);
        ColumnEntry col = getColumn(SectionPos.getZeroNode(section));
        int y = SectionPos.y(section);
        if (col == null || !col.hasTopSection || col.topSectionY == currentLowestY || y >= col.topSectionY) {
            return 15;
        }
        DataLayer layer = col.getSection(y);
        int localY = SectionPos.sectionRelative(BlockPos.getY(blockPos));
        if (layer == null) {
            int limit = Math.min(col.topSectionY, col.minY + col.sections.length);
            for (int above = Math.max(y + 1, col.minY); above < limit; above++) {
                layer = col.getSection(above);
                if (layer != null) break;
            }
            if (layer == null) return 15;
            localY = 0;
        }
        return layer.get(SectionPos.sectionRelative(BlockPos.getX(blockPos)), localY,
            SectionPos.sectionRelative(BlockPos.getZ(blockPos)));
    }

    /**
     * Immutable chunk-column light record. Acts directly as a singly-linked hash-bucket node to avoid extra wrapper
     * allocations in the common 1-column-per-bucket case.
     */
    public static final class ColumnEntry {
        public final long colKey;
        public final int minY;
        public final DataLayer[] sections;
        public final boolean hasTopSection;
        public final int topSectionY;
        final ColumnEntry next;

        ColumnEntry(long colKey, int minY, DataLayer[] sections, boolean hasTopSection, int topSectionY, ColumnEntry next) {
            this.colKey = colKey;
            this.minY = minY;
            this.sections = sections;
            this.hasTopSection = hasTopSection;
            this.topSectionY = topSectionY;
            this.next = next;
        }

        public DataLayer getSection(int sectionY) {
            int idx = sectionY - minY;
            DataLayer[] arr = this.sections;
            return (idx >= 0 && idx < arr.length) ? arr[idx] : null;
        }

        ColumnEntry withNext(ColumnEntry newNext) {
            if (this.next == newNext) return this;
            return new ColumnEntry(colKey, minY, sections, hasTopSection, topSectionY, newNext);
        }

        int nonNullCount() {
            int c = 0;
            for (DataLayer d : sections) {
                if (d != null) c++;
            }
            return c;
        }
    }

    /**
     * Single-threaded reusable batch builder owned by one {@code LayerLightSectionStorage} instance.
     * Mutates only freshly allocated copy-on-write arrays before publishing the resulting immutable snapshot.
     */
    public static final class Updater {
        private static final int MAX_RETAINED_COLUMNS = 4096;
        private static final int MAX_RETAINED_LIST_CAPACITY = 128;
        private Long2ObjectOpenHashMap<LongArrayList> dirtyByColumn = new Long2ObjectOpenHashMap<>(32);
        private final java.util.ArrayList<LongArrayList> freeLists = new java.util.ArrayList<>(32);
        private final boolean[] groupCopied = new boolean[ROOT_SIZE];
        // One owner, one column at a time. Taller batches use temporary storage.
        private final DataLayer[] layerScratch = new DataLayer[32];

        public CowLightSectionSnapshot apply(
            CowLightSectionSnapshot prev,
            LongSet changedSections,
            LongSet dirtySections,
            LongSet dirtyTopColumns,
            LongFunction<DataLayer> authoritativeLayerLookup,
            Long2IntOpenHashMap authoritativeTopSections,
            int newCurrentLowestY
        ) {
            try {
                return buildSnapshot(prev, changedSections, dirtySections, dirtyTopColumns,
                    authoritativeLayerLookup, authoritativeTopSections, newCurrentLowestY);
            } finally {
                // A failed lookup can leave many unprocessed columns. Never keep a spike's table
                // or its remaining lists until the next publication, which may never arrive.
                if (dirtyByColumn.size() > MAX_RETAINED_COLUMNS) {
                    dirtyByColumn = new Long2ObjectOpenHashMap<>(32);
                } else {
                    dirtyByColumn.clear();
                }
            }
        }

        private CowLightSectionSnapshot buildSnapshot(
            CowLightSectionSnapshot prev,
            LongSet changedSections,
            LongSet dirtySections,
            LongSet dirtyTopColumns,
            LongFunction<DataLayer> authoritativeLayerLookup,
            Long2IntOpenHashMap authoritativeTopSections,
            int newCurrentLowestY
        ) {
            int dirtySectionOps = 0;

            if (changedSections != null && !changedSections.isEmpty()) {
                LongIterator it = changedSections.iterator();
                while (it.hasNext()) {
                    long sectionPos = it.nextLong();
                    addDirtySection(sectionPos);
                    dirtySectionOps++;
                }
            }
            if (dirtySections != null && !dirtySections.isEmpty()) {
                LongIterator it = dirtySections.iterator();
                while (it.hasNext()) {
                    long sectionPos = it.nextLong();
                    if (changedSections == null || !changedSections.contains(sectionPos)) {
                        addDirtySection(sectionPos);
                        dirtySectionOps++;
                    }
                }
            }
            if (dirtyTopColumns != null && !dirtyTopColumns.isEmpty()) {
                LongIterator it = dirtyTopColumns.iterator();
                while (it.hasNext()) {
                    long colKey = it.nextLong();
                    dirtyByColumn.computeIfAbsent(colKey, k -> borrowList());
                }
            }

            if (dirtyByColumn.isEmpty() && newCurrentLowestY == prev.currentLowestY) {
                return prev;
            }

            ColumnEntry[][] newRoot = null;
            Arrays.fill(groupCopied, false);
            int colDelta = 0;
            int secDelta = 0;
            int groupsCopiedCount = 0;
            long possiblyEmptyGroups = 0;
            int dirtyCols = dirtyByColumn.size();

            var entryIt = dirtyByColumn.long2ObjectEntrySet().fastIterator();
            while (entryIt.hasNext()) {
                var entry = entryIt.next();
                long colKey = entry.getLongKey();
                LongArrayList sectionList = entry.getValue();

                long h = HashCommon.mix(colKey);
                int i0 = (int) h & ROOT_MASK;
                int i1 = (int) (h >>> 6) & LEAF_MASK;

                ColumnEntry[] existingGroup = newRoot != null ? newRoot[i0] : prev.root[i0];
                ColumnEntry bucketHead = existingGroup != null ? existingGroup[i1] : null;
                ColumnEntry oldCol = findInChain(bucketHead, colKey);

                int oldNonNull = oldCol != null ? oldCol.nonNullCount() : 0;
                int dirtyCount = sectionList.size();
                DataLayer[] layers = dirtyCount <= layerScratch.length ? layerScratch : new DataLayer[dirtyCount];
                ColumnEntry newCol;
                try {
                    newCol = buildUpdatedColumn(colKey, oldCol, sectionList, layers,
                        authoritativeLayerLookup, authoritativeTopSections);
                } finally {
                    // Never pin a generation after publication or a failed lookup.
                    if (layers == layerScratch) Arrays.fill(layerScratch, 0, dirtyCount, null);
                    recycleList(sectionList);
                }

                int newNonNull = newCol != null ? newCol.nonNullCount() : 0;
                secDelta += (newNonNull - oldNonNull);
                if (oldCol == null && newCol != null) colDelta++;
                else if (oldCol != null && newCol == null) colDelta--;

                if (oldCol == null && newCol == null) {
                    continue;
                }

                if (newRoot == null) {
                    newRoot = prev.root.clone();
                }
                if (!groupCopied[i0]) {
                    newRoot[i0] = existingGroup != null ? existingGroup.clone() : new ColumnEntry[LEAF_SIZE];
                    groupCopied[i0] = true;
                    groupsCopiedCount++;
                }

                ColumnEntry newHead = replaceInChain(bucketHead, colKey, newCol);
                newRoot[i0][i1] = newHead;
                if (newHead == null) possiblyEmptyGroups |= 1L << i0;
            }

            // Only check groups that lost a bucket, once per batch. A partial unload may
            // retire every column in one group while the rest of the world remains live.
            while (possiblyEmptyGroups != 0) {
                int group = Long.numberOfTrailingZeros(possiblyEmptyGroups);
                possiblyEmptyGroups &= possiblyEmptyGroups - 1;
                if (isEmptyGroup(newRoot[group])) newRoot[group] = null;
            }
            TOTAL_SWAPS.increment();
            TOTAL_DIRTY_SECTIONS.add(dirtySectionOps);
            TOTAL_DIRTY_COLUMNS.add(dirtyCols);
            TOTAL_GROUPS_COPIED.add(groupsCopiedCount);

            int columns = Math.max(0, prev.columnCount + colDelta);
            ColumnEntry[][] publishedRoot = newRoot != null ? newRoot : prev.root;
            return new CowLightSectionSnapshot(
                columns == 0 ? EMPTY_ROOT : publishedRoot,
                newCurrentLowestY,
                columns,
                Math.max(0, prev.sectionCount + secDelta)
            );
        }

        private static boolean isEmptyGroup(ColumnEntry[] group) {
            for (ColumnEntry head : group) if (head != null) return false;
            return true;
        }

        private void addDirtySection(long sectionPos) {
            long colKey = SectionPos.getZeroNode(sectionPos);
            LongArrayList list = dirtyByColumn.get(colKey);
            if (list == null) {
                list = borrowList();
                dirtyByColumn.put(colKey, list);
            }
            list.add(sectionPos);
        }

        private LongArrayList borrowList() {
            int n = freeLists.size();
            if (n > 0) {
                LongArrayList list = freeLists.remove(n - 1);
                list.clear();
                return list;
            }
            return new LongArrayList(8);
        }

        private void recycleList(LongArrayList list) {
            if (freeLists.size() < 64 && list.elements().length <= MAX_RETAINED_LIST_CAPACITY) {
                list.clear();
                freeLists.add(list);
            }
        }

        private static ColumnEntry findInChain(ColumnEntry head, long colKey) {
            for (ColumnEntry e = head; e != null; e = e.next) {
                if (e.colKey == colKey) return e;
            }
            return null;
        }

        private static ColumnEntry replaceInChain(ColumnEntry head, long colKey, ColumnEntry replacement) {
            // Remove existing entry for colKey (if present) by rebuilding only the prefix before it.
            ColumnEntry withoutOld = removeFromChain(head, colKey);
            if (replacement == null) {
                return withoutOld;
            }
            return replacement.withNext(withoutOld);
        }

        private static ColumnEntry removeFromChain(ColumnEntry head, long colKey) {
            if (head == null) return null;
            if (head.colKey == colKey) return head.next;
            ColumnEntry nextRemoved = removeFromChain(head.next, colKey);
            if (nextRemoved == head.next) return head;
            return head.withNext(nextRemoved);
        }

        private static ColumnEntry buildUpdatedColumn(
            long colKey,
            ColumnEntry oldCol,
            LongArrayList dirtySectionPositions,
            DataLayer[] layers,
            LongFunction<DataLayer> authoritativeLayerLookup,
            Long2IntOpenHashMap authoritativeTopSections
        ) {
            boolean hasTop = false;
            int topY = Integer.MAX_VALUE;
            if (authoritativeTopSections != null && authoritativeTopSections.containsKey(colKey)) {
                hasTop = true;
                topY = authoritativeTopSections.get(colKey);
            }

            if (dirtySectionPositions.isEmpty()) {
                // Only topSection metadata changed.
                DataLayer[] existingSections = oldCol != null ? oldCol.sections : EMPTY_SECTIONS;
                int existingMinY = oldCol != null ? oldCol.minY : 0;
                if (existingSections.length == 0 && !hasTop) {
                    return null;
                }
                return new ColumnEntry(colKey, existingMinY, existingSections, hasTop, topY, null);
            }

            int minY = Integer.MAX_VALUE;
            int maxY = Integer.MIN_VALUE;

            if (oldCol != null && oldCol.sections.length > 0) {
                minY = oldCol.minY;
                maxY = oldCol.minY + oldCol.sections.length - 1;
            }

            // Read each dirty section once. Only live layers can expand the span, so
            // an outlying removal cannot force a large sparse allocation.
            int dirtyCount = dirtySectionPositions.size();
            for (int i = 0; i < dirtyCount; i++) {
                long sp = dirtySectionPositions.getLong(i);
                DataLayer layer = authoritativeLayerLookup.apply(sp);
                layers[i] = layer;
                if (layer != null) {
                    int sy = SectionPos.y(sp);
                    if (sy < minY) minY = sy;
                    if (sy > maxY) maxY = sy;
                }
            }

            if (minY > maxY) {
                // No non-null sections remain.
                return hasTop ? new ColumnEntry(colKey, 0, EMPTY_SECTIONS, true, topY, null) : null;
            }

            int span = maxY - minY + 1;
            DataLayer[] nextSections = new DataLayer[span];
            if (oldCol != null && oldCol.sections.length > 0) {
                System.arraycopy(oldCol.sections, 0, nextSections, oldCol.minY - minY, oldCol.sections.length);
            }

            for (int i = 0; i < dirtyCount; i++) {
                long sp = dirtySectionPositions.getLong(i);
                int sy = SectionPos.y(sp);
                int idx = sy - minY;
                if (idx >= 0 && idx < span) {
                    nextSections[idx] = layers[i];
                }
            }

            // Trim leading and trailing nulls so unloaded sections shrink immediately.
            int firstNonNull = 0;
            while (firstNonNull < span && nextSections[firstNonNull] == null) {
                firstNonNull++;
            }
            if (firstNonNull == span) {
                return hasTop ? new ColumnEntry(colKey, 0, EMPTY_SECTIONS, true, topY, null) : null;
            }
            int lastNonNull = span - 1;
            while (lastNonNull > firstNonNull && nextSections[lastNonNull] == null) {
                lastNonNull--;
            }

            DataLayer[] trimmed;
            int finalMinY = minY + firstNonNull;
            if (firstNonNull == 0 && lastNonNull == span - 1) {
                trimmed = nextSections;
            } else {
                int trimmedLen = lastNonNull - firstNonNull + 1;
                trimmed = new DataLayer[trimmedLen];
                System.arraycopy(nextSections, firstNonNull, trimmed, 0, trimmedLen);
            }
            return new ColumnEntry(colKey, finalMinY, trimmed, hasTop, topY, null);
        }
    }
}
