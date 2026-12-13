package dev.felle.optimizations.render.gpu;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.GpuFence;
import com.mojang.renderpearl.api.device.GpuDevice;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * Bounded, fence-synchronized dynamic vertex buffer ring for per-instance uploads.
 *
 * <p>Uses {@link CommandEncoder#writeToBuffer(GpuBufferSlice, ByteBuffer)} so it works without persistent mapping.
 * Never blocks waiting on GPU completion: when all slots hold unsignaled fences, {@link #acquireSlot(long)} returns
 * {@code null} immediately so the caller routes the frame to the original path.
 */
public final class FencedInstanceRing implements AutoCloseable {
    public interface BufferOps {
        GpuBuffer allocate(String label, long bytes);
        GpuFence createFence();
        void write(GpuBufferSlice slice, ByteBuffer data);
        boolean isSignaled(GpuFence fence);
        void closeFence(GpuFence fence);
        void closeBuffer(GpuBuffer buffer);
    }

    private static final BufferOps RENDER_PEARL_OPS = new BufferOps() {
        @Override
        public GpuBuffer allocate(String label, long bytes) {
            GpuDevice device = RenderSystem.getDevice();
            return device.createBuffer(() -> label, GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_COPY_DST, bytes);
        }

        @Override
        public GpuFence createFence() {
            return RenderSystem.getDevice().createCommandEncoder().createFence();
        }

        @Override
        public void write(GpuBufferSlice slice, ByteBuffer data) {
            RenderSystem.getDevice().createCommandEncoder().writeToBuffer(slice, data);
        }

        @Override
        public boolean isSignaled(GpuFence fence) {
            return fence.awaitCompletion(0L);
        }

        @Override
        public void closeFence(GpuFence fence) {
            fence.close();
        }

        @Override
        public void closeBuffer(GpuBuffer buffer) {
            if (!buffer.isClosed()) buffer.close();
        }
    };

    public static final class Slot {
        final int index;
        GpuBuffer buffer;
        long capacityBytes;
        GpuFence inFlightFence;
        long fenceCreatedFrame;
        boolean inUse;
        final List<AutoCloseable> pinnedUntilComplete = new ArrayList<>();

        Slot(int index) {
            this.index = index;
        }

        public GpuBuffer buffer() {
            return buffer;
        }

        public long capacityBytes() {
            return capacityBytes;
        }

        public void pin(AutoCloseable resource) {
            if (resource != null) pinnedUntilComplete.add(resource);
        }
    }

    private static final class RetiredResource {
        final GpuBuffer buffer;
        final long bytes;
        GpuFence fence;
        final long createdFrame;

        RetiredResource(GpuBuffer buffer, long bytes, GpuFence fence, long createdFrame) {
            this.buffer = buffer;
            this.bytes = bytes;
            this.fence = fence;
            this.createdFrame = createdFrame;
        }
    }

    private final String labelPrefix;
    private final int slotCount;
    private final long maxBytesPerSlot;
    private final BufferOps ops;
    private final Slot[] slots;
    private final ArrayDeque<RetiredResource> retired = new ArrayDeque<>();
    private final List<Runnable> onFenceCompleteCallbacks = new ArrayList<>();

    private int cursor;
    private long activeBufferBytes;
    private long retiredBytes;
    private long peakCombinedBytes;
    private long busyFallbacks;
    private long oversizedRejects;
    private long oldestFenceAgeFrames;

    public FencedInstanceRing(String labelPrefix, int slotCount, long maxBytesPerSlot) {
        this(labelPrefix, slotCount, maxBytesPerSlot, RENDER_PEARL_OPS);
    }

    public FencedInstanceRing(String labelPrefix, int slotCount, long maxBytesPerSlot, BufferOps ops) {
        if (slotCount < 1 || maxBytesPerSlot < 64) {
            throw new IllegalArgumentException("Invalid ring dimensions");
        }
        this.labelPrefix = labelPrefix;
        this.slotCount = slotCount;
        this.maxBytesPerSlot = maxBytesPerSlot;
        this.ops = ops;
        this.slots = new Slot[slotCount];
        for (int i = 0; i < slotCount; i++) {
            this.slots[i] = new Slot(i);
        }
    }

    /** Polls all in-flight fences with zero timeout and releases completed retired buffers. */
    public void poll(long currentFrame) {
        long maxAge = 0L;
        for (Slot slot : slots) {
            if (slot.inFlightFence != null) {
                if (ops.isSignaled(slot.inFlightFence)) {
                    ops.closeFence(slot.inFlightFence);
                    slot.inFlightFence = null;
                    slot.pinnedUntilComplete.clear();
                } else {
                    maxAge = Math.max(maxAge, Math.max(0L, currentFrame - slot.fenceCreatedFrame));
                }
            }
        }
        Iterator<RetiredResource> it = retired.iterator();
        while (it.hasNext()) {
            RetiredResource res = it.next();
            if (res.fence == null || ops.isSignaled(res.fence)) {
                if (res.fence != null) ops.closeFence(res.fence);
                if (res.buffer != null) ops.closeBuffer(res.buffer);
                retiredBytes -= res.bytes;
                it.remove();
            } else {
                maxAge = Math.max(maxAge, Math.max(0L, currentFrame - res.createdFrame));
            }
        }
        oldestFenceAgeFrames = maxAge;
        if (!onFenceCompleteCallbacks.isEmpty() && retired.isEmpty()) {
            for (Runnable r : onFenceCompleteCallbacks) r.run();
            onFenceCompleteCallbacks.clear();
        }
    }

    /**
     * Reserves a free ring slot without allocating/resizing yet. Returns {@code null} immediately without blocking if
     * all slots currently hold unsignaled fences.
     */
    public Slot reserveFreeSlot(long currentFrame) {
        poll(currentFrame);
        for (int attempt = 0; attempt < slotCount; attempt++) {
            int idx = (cursor + attempt) % slotCount;
            Slot slot = slots[idx];
            if (slot.inUse || slot.inFlightFence != null) continue;
            slot.inUse = true;
            cursor = (idx + 1) % slotCount;
            return slot;
        }
        busyFallbacks++;
        return null;
    }

    /** Ensures a previously reserved slot has at least {@code minBytes} GPU buffer capacity. */
    public boolean ensureSlotCapacity(Slot slot, long minBytes) {
        if (slot == null || minBytes <= 0 || minBytes > maxBytesPerSlot) {
            if (minBytes > maxBytesPerSlot) oversizedRejects++;
            return false;
        }
        if (slot.buffer == null || slot.capacityBytes < minBytes) {
            long nextCap = Math.min(maxBytesPerSlot, Math.max(minBytes, Math.max(16_384L, slot.capacityBytes * 2L)));
            if (slot.buffer != null) {
                activeBufferBytes -= slot.capacityBytes;
                ops.closeBuffer(slot.buffer);
                slot.buffer = null;
                slot.capacityBytes = 0L;
            }
            slot.buffer = ops.allocate(labelPrefix + "-slot-" + slot.index, nextCap);
            slot.capacityBytes = nextCap;
            activeBufferBytes += nextCap;
            peakCombinedBytes = Math.max(peakCombinedBytes, totalReservedBytes());
        }
        return true;
    }

    /**
     * Acquires a free ring slot with at least {@code minBytes} capacity. Returns {@code null} without blocking if
     * every slot has an unsignaled fence or if {@code minBytes} exceeds {@link #maxBytesPerSlot}.
     */
    public Slot acquireSlot(long minBytes, long currentFrame) {
        if (minBytes <= 0 || minBytes > maxBytesPerSlot) {
            poll(currentFrame);
            if (minBytes > maxBytesPerSlot) oversizedRejects++;
            return null;
        }
        Slot slot = reserveFreeSlot(currentFrame);
        if (slot == null) return null;
        ensureSlotCapacity(slot, minBytes);
        return slot;
    }

    public void upload(Slot slot, ByteBuffer data, long byteLength) {
        if (byteLength <= 0) return;
        ByteBuffer view = data.slice(0, (int) byteLength);
        ops.write(slot.buffer.slice(0L, byteLength), view);
    }

    /** Marks a slot submitted and attaches a completion fence (must be called outside any RenderPass). */
    public void commitAndFence(Slot slot, long currentFrame) {
        if (slot == null) return;
        slot.inUse = false;
        slot.inFlightFence = ops.createFence();
        slot.fenceCreatedFrame = currentFrame;
    }

    /** Releases a slot that was acquired but never drawn (no fence required). */
    public void abandon(Slot slot) {
        if (slot == null) return;
        slot.inUse = false;
        slot.pinnedUntilComplete.clear();
    }

    /** Retires an external GPU buffer behind a fence (e.g., on cache eviction or generation invalidation). */
    public void retireBuffer(GpuBuffer buffer, long bytes, long currentFrame) {
        if (buffer == null) return;
        GpuFence fence = ops.createFence();
        retired.addLast(new RetiredResource(buffer, bytes, fence, currentFrame));
        retiredBytes += bytes;
        peakCombinedBytes = Math.max(peakCombinedBytes, totalReservedBytes());
    }

    public long activeBufferBytes() {
        return activeBufferBytes;
    }

    public long retiredBytes() {
        return retiredBytes;
    }

    public long totalReservedBytes() {
        return activeBufferBytes + retiredBytes;
    }

    public long peakCombinedBytes() {
        return peakCombinedBytes;
    }

    public long busyFallbacks() {
        return busyFallbacks;
    }

    public long oversizedRejects() {
        return oversizedRejects;
    }

    public long oldestFenceAgeFrames() {
        return oldestFenceAgeFrames;
    }

    public int retiredCount() {
        return retired.size();
    }

    public int busySlotCount() {
        int n = 0;
        for (Slot s : slots) {
            if (s.inUse || s.inFlightFence != null) n++;
        }
        return n;
    }

    @Override
    public void close() {
        for (Slot slot : slots) {
            if (slot.inFlightFence != null) {
                ops.closeFence(slot.inFlightFence);
                slot.inFlightFence = null;
            }
            if (slot.buffer != null) {
                ops.closeBuffer(slot.buffer);
                slot.buffer = null;
            }
            slot.capacityBytes = 0L;
            slot.inUse = false;
            slot.pinnedUntilComplete.clear();
        }
        activeBufferBytes = 0L;
        while (!retired.isEmpty()) {
            RetiredResource res = retired.removeFirst();
            if (res.fence != null) ops.closeFence(res.fence);
            if (res.buffer != null) ops.closeBuffer(res.buffer);
        }
        retiredBytes = 0L;
    }
}
