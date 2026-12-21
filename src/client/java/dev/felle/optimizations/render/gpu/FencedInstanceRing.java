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
import java.util.Objects;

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
        // A draw may already have reached the device even if fence creation failed.
        boolean needsFence;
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

    public static final boolean IDLE_POLL = Boolean.parseBoolean(System.getProperty("fellesopt.idlePoll", "true"));
    // Render-thread owned. Zero fence age does not imply completion on the submission frame.
    private boolean slotScanRequired;
    private long idlePolls;
    public long idlePolls() { return idlePolls; }
    public long maxBytesPerSlot() { return maxBytesPerSlot; }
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
        if (IDLE_POLL && !slotScanRequired && retired.isEmpty() && onFenceCompleteCallbacks.isEmpty()) {
            idlePolls++;
            return;
        }
        pollPending(currentFrame);
    }

    private void pollPending(long currentFrame) {
        boolean stillInFlight = false;
        long maxAge = 0L;
        for (Slot slot : slots) {
            if (slot.inFlightFence != null) {
                if (ops.isSignaled(slot.inFlightFence)) {
                    ops.closeFence(slot.inFlightFence);
                    slot.inFlightFence = null;
                    slot.pinnedUntilComplete.clear();
                } else {
                    stillInFlight = true;
                    maxAge = Math.max(maxAge, Math.max(0L, currentFrame - slot.fenceCreatedFrame));
                }
            }
        }
        // Publish only after a successful slot scan, before a completion callback can submit again.
        if (IDLE_POLL) slotScanRequired = stillInFlight;
        if (!retired.isEmpty()) {
            Iterator<RetiredResource> it = retired.iterator();
            while (it.hasNext()) {
                RetiredResource res = it.next();
                if (res.fence == null || ops.isSignaled(res.fence)) {
                    releaseRetired(res);
                    it.remove();
                } else {
                    maxAge = Math.max(maxAge, Math.max(0L, currentFrame - res.createdFrame));
                }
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
        if (slot == null || !slot.inUse || slot.needsFence || minBytes <= 0 || minBytes > maxBytesPerSlot) {
            if (minBytes > maxBytesPerSlot) oversizedRejects++;
            return false;
        }
        if (slot.buffer == null || slot.capacityBytes < minBytes) {
            long nextCap = Math.min(maxBytesPerSlot, Math.max(minBytes, Math.max(16_384L, slot.capacityBytes * 2L)));
            if (slot.buffer != null) releaseSlotBuffer(slot);
            slot.buffer = Objects.requireNonNull(ops.allocate(labelPrefix + "-slot-" + slot.index, nextCap),
                    "Missing instance buffer");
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
        try {
            if (ensureSlotCapacity(slot, minBytes)) return slot;
            abandon(slot);
            return null;
        } catch (RuntimeException | Error failure) {
            abandon(slot);
            throw failure;
        }
    }

    public void upload(Slot slot, ByteBuffer data, long byteLength) {
        if (byteLength <= 0) return;
        if (!slot.inUse || slot.needsFence) throw new IllegalStateException("Instance slot cannot be written");
        ByteBuffer view = data.slice(0, (int) byteLength);
        ops.write(slot.buffer.slice(0L, byteLength), view);
    }

    /** Marks a slot submitted and attaches a completion fence (must be called outside any RenderPass). */
    public void commitAndFence(Slot slot, long currentFrame) {
        if (slot == null) return;
        if (!slot.inUse) throw new IllegalStateException("Instance slot not reserved");
        slot.needsFence = true;
        slot.inFlightFence = Objects.requireNonNull(ops.createFence(), "Missing instance fence");
        slot.needsFence = false;
        slot.inUse = false;
        if (IDLE_POLL) slotScanRequired = true;
        slot.fenceCreatedFrame = currentFrame;
    }

    /** Releases a slot that was acquired but never drawn (no fence required). */
    public void abandon(Slot slot) {
        if (slot == null) return;
        if (slot.needsFence || slot.inFlightFence != null) throw new IllegalStateException("Cannot abandon submitted slot");
        slot.inUse = false;
        slot.pinnedUntilComplete.clear();
    }

    /** Retires an external GPU buffer behind a fence (e.g., on cache eviction or generation invalidation). */
    public void retireBuffer(GpuBuffer buffer, long bytes, long currentFrame) {
        if (buffer == null) return;
        GpuFence fence = Objects.requireNonNull(ops.createFence(), "Missing retirement fence");
        retired.addLast(new RetiredResource(buffer, bytes, fence, currentFrame));
        retiredBytes += bytes;
        peakCombinedBytes = Math.max(peakCombinedBytes, totalReservedBytes());
    }

    /** Publish the new index buffer only after the previous buffer has a retirement fence. */
    GpuBuffer replaceIndexBuffer(GpuBuffer previous, long previousBytes, GpuBuffer replacement,
                                 long expectedBytes, long currentFrame) {
        Objects.requireNonNull(replacement, "Missing index buffer");
        if (replacement == previous) throw new IllegalStateException("Aliased index buffer");
        try {
            if (replacement.isClosed() || replacement.size() != expectedBytes) {
                throw new IllegalStateException("Invalid index buffer");
            }
            if (previous != null) retireBuffer(previous, previousBytes, currentFrame);
            return replacement;
        } catch (RuntimeException | Error failure) {
            // No draw can reference this unpublished buffer. Leave the previous handle live.
            try {
                if (!replacement.isClosed()) replacement.close();
            } catch (RuntimeException | Error cleanup) {
                if (cleanup != failure) failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    private void releaseSlotBuffer(Slot slot) {
        boolean released = false;
        try {
            ops.closeBuffer(slot.buffer);
            released = true;
        } finally {
            // Some backends throw after the handle has already been closed.
            if (released || slot.buffer.isClosed()) {
                activeBufferBytes -= slot.capacityBytes;
                slot.buffer = null;
                slot.capacityBytes = 0L;
            }
        }
    }

    private void releaseRetired(RetiredResource res) {
        if (res.fence != null) {
            ops.closeFence(res.fence);
            // If buffer cleanup fails, the next poll must not touch the closed fence.
            res.fence = null;
        }
        if (!res.buffer.isClosed()) ops.closeBuffer(res.buffer);
        retiredBytes -= res.bytes;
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
            if (slot.buffer != null) releaseSlotBuffer(slot);
            slot.inUse = false;
            slot.needsFence = false;
            slot.pinnedUntilComplete.clear();
        }
        while (!retired.isEmpty()) {
            releaseRetired(retired.getFirst());
            retired.removeFirst();
        }
        // Force one full poll on reuse after close to refresh any pre-close age.
        if (IDLE_POLL) slotScanRequired = true;
    }
}
