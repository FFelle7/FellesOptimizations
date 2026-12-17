package dev.felle.optimizations.render.gpu;

import dev.felle.optimizations.core.HardwareCapabilityProfile;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Shared bounded pooling policy and lightweight runtime counters for RenderPearl's
 * {@code TransientBlockAllocator} warm-block retention and portable {@code GlTransientMemory$Fallback}
 * 2-frame ring + DSA upload path.
 */
public final class TransientMemoryPool {
    private static final int DEFAULT_MAX_WARM_BLOCKS = 8;
    private static final int LOW_MEM_MAX_WARM_BLOCKS = 4;
    private static final int VERY_LOW_MEM_MAX_WARM_BLOCKS = 2;
    public static final int IDLE_FRAMES_BEFORE_TRIM = 120;
    public static final int IDLE_TRIM_STEP_RESET = 110;

    private static final java.util.concurrent.atomic.AtomicInteger ACTIVE_FALLBACKS =
            new java.util.concurrent.atomic.AtomicInteger();
    // Render-thread-only transient handoff for zero-padding strided Fallback push-constant upload.
    private static int pendingStridedCount;
    private static int pendingStridedRecordSize;
    private static int pendingStridedStride;

    private static long blocksRetained;
    private static long blocksTrimmed;
    private static long fallbackRotations;
    private static long fallbackSubDataUploads;
    private static long fallbackMultiUploads;
    private static long terrainPushBatches;
    private static long terrainPushRegionsBatched;
    private static long terrainPushFallbacks;
    private static long mutableRangeMaps;
    private static long mutableRangeBytesSaved;
    private static long spriteTicksRan;
    private static long spriteTicksSkipped;
    private static long guiLayersPruned;

    private TransientMemoryPool() {}

    public static void registerFallbackInstance() {
        ACTIVE_FALLBACKS.incrementAndGet();
    }

    public static void unregisterFallbackInstance() {
        ACTIVE_FALLBACKS.updateAndGet(v -> v > 0 ? v - 1 : 0);
    }

    public static boolean hasActiveFallback() {
        return ACTIVE_FALLBACKS.get() > 0;
    }

    public static void beginStridedUpload(int count, int recordSize, int stride) {
        pendingStridedCount = count;
        pendingStridedRecordSize = recordSize;
        pendingStridedStride = stride;
    }

    public static int consumeStridedUploadCount() {
        int c = pendingStridedCount;
        pendingStridedCount = 0;
        return c;
    }

    public static int stridedRecordSize() {
        return pendingStridedRecordSize;
    }

    public static int stridedStride() {
        return pendingStridedStride;
    }

    public static void clearStridedUpload() {
        pendingStridedCount = 0;
    }

    public static int maxWarmBlocks() {
        return maxWarmBlocksFor(Runtime.getRuntime().maxMemory(), HardwareCapabilityProfile.current());
    }

    public static int maxWarmBlocksFor(long maxHeapBytes, HardwareCapabilityProfile profile) {
        long maxHeapMiB = maxHeapBytes / (1024L * 1024L);
        if (maxHeapMiB > 0L && maxHeapMiB <= 2048L) {
            return VERY_LOW_MEM_MAX_WARM_BLOCKS;
        }
        if ((maxHeapMiB > 0L && maxHeapMiB <= 3072L)
                || (profile != null && (profile.isIntegratedOrConstrainedGpu()
                        || profile.vendor() == HardwareCapabilityProfile.GpuVendor.INTEL))) {
            return LOW_MEM_MAX_WARM_BLOCKS;
        }
        return DEFAULT_MAX_WARM_BLOCKS;
    }

    /** Computes aligned per-region push-constant record stride, returning {@code -1} on invalid alignment. */
    public static int alignRecordStride(int recordSize, int alignment) {
        if (recordSize <= 0 || alignment <= 0) {
            return -1;
        }
        long stride = ((long) recordSize + alignment - 1L) / alignment * alignment;
        return stride > Integer.MAX_VALUE ? -1 : (int) stride;
    }

    public static void recordRetained(int count) {
        blocksRetained += count;
    }

    public static void recordTrimmed(int count) {
        blocksTrimmed += count;
    }

    public static void recordFallbackRotation() {
        fallbackRotations++;
    }

    public static void recordFallbackSubData() {
        fallbackSubDataUploads++;
    }

    public static void recordFallbackMultiUpload() {
        fallbackMultiUploads++;
    }

    public static void recordTerrainPushBatch(int regions) {
        terrainPushBatches++;
        terrainPushRegionsBatched += regions;
    }

    public static void recordTerrainPushFallback() {
        terrainPushFallbacks++;
    }

    public static void recordMutableRangeMap(long bytesAvoided) {
        mutableRangeMaps++;
        if (bytesAvoided > 0L) {
            mutableRangeBytesSaved += bytesAvoided;
        }
    }

    public static void recordSpriteTickRan() {
        spriteTicksRan++;
    }

    public static void recordSpriteTickSkipped() {
        spriteTicksSkipped++;
    }

    public static void recordGuiLayerPruned() {
        guiLayersPruned++;
    }

    public static Map<String, Object> health() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("maxWarmBlocks", maxWarmBlocks());
        out.put("blocksRetained", blocksRetained);
        out.put("blocksTrimmed", blocksTrimmed);
        out.put("fallbackRotations", fallbackRotations);
        out.put("fallbackSubDataUploads", fallbackSubDataUploads);
        out.put("fallbackMultiUploads", fallbackMultiUploads);
        out.put("terrainPushBatches", terrainPushBatches);
        out.put("terrainPushRegionsBatched", terrainPushRegionsBatched);
        out.put("terrainPushFallbacks", terrainPushFallbacks);
        out.put("mutableRangeMaps", mutableRangeMaps);
        out.put("mutableRangeBytesSaved", mutableRangeBytesSaved);
        out.put("spriteTicksRan", spriteTicksRan);
        out.put("spriteTicksSkipped", spriteTicksSkipped);
        out.put("guiLayersPruned", guiLayersPruned);
        out.put("glStateCache", GlStateCache.health());
        return out;
    }
}
