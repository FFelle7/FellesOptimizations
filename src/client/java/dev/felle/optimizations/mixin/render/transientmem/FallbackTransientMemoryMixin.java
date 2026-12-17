package dev.felle.optimizations.mixin.render.transientmem;

import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.buffers.TransientMemory;
import com.mojang.renderpearl.backend.opengl.DirectStateAccess;
import com.mojang.renderpearl.backend.opengl.GlBuffer;
import com.mojang.renderpearl.backend.opengl.GlStateManager;
import com.mojang.renderpearl.backend.opengl.GlUtil;
import com.mojang.renderpearl.backend.util.TransientBlockAllocator;
import dev.felle.optimizations.render.gpu.TransientMemoryPool;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntComparator;
import it.unimi.dsi.fastutil.objects.ReferenceArrayList;
import java.nio.ByteBuffer;
import java.util.List;
import net.minecraft.util.Mth;
import org.lwjgl.opengl.ARBDirectStateAccess;
import org.lwjgl.opengl.GL33C;
import org.lwjgl.system.MemoryUtil;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Portable optimization for RenderPearl's {@code GlTransientMemory$Fallback} path (used on GPUs without
 * {@code ARB_buffer_storage} persistent mapping, including non-qualified NVIDIA configs, Intel Gen7,
 * and portable mode).
 *
 * <ol>
 *   <li>Adds a 2-slot fenced rotation ring matching {@code GlCommandEncoder.submit()}'s existing 2-frame
 *       {@code awaitSubmit(currentSubmitIndex - 2)} synchronization, preventing Frame N+1 from overwriting
 *       still-in-flight GL buffers from Frame N (eliminating driver ghosting and {@code glClientWaitSync} stalls).</li>
 *   <li>Replaces per-upload {@code glBindBuffer + glMapBufferRange + glUnmapBuffer + glBindBuffer(0)} with
 *       bindless {@code ARBDirectStateAccess.nglMapNamedBufferRange(..., GL_MAP_WRITE | INVALIDATE_RANGE | UNSYNCHRONIZED)}
 *       on DSA GPUs (avoiding intra-frame synchronization hazards while eliminating 200+ {@code glBindBuffer} calls/frame),
 *       and avoids redundant {@code glBindBuffer} calls across {@code multiUploadGpu} slices on GL 3.3 Core.</li>
 * </ol>
 */
@Mixin(targets = "com.mojang.renderpearl.backend.opengl.GlTransientMemory$Fallback", remap = false)
public abstract class FallbackTransientMemoryMixin {
    /** GL_MAP_WRITE_BIT (2) | GL_MAP_INVALIDATE_RANGE_BIT (4) | GL_MAP_UNSYNCHRONIZED_BIT (32). */
    @Unique private static final int MAP_FLAGS = 38;

    @Shadow @Final private TransientBlockAllocator<?> blockAllocator;

    @Unique private final Runnable[] fellesopt$rotations = new Runnable[2];
    @Unique private int fellesopt$slot;
    /** 0 = unknown, 1 = DirectStateAccess$Core (GL_ARB_direct_state_access), -1 = Emulated GL 3.3. */
    @Unique private int fellesopt$coreDsaState;
    @Unique private boolean fellesopt$registered;

    @Inject(method = "<init>", at = @At("TAIL"), remap = false)
    private void fellesopt$onConstruct(CallbackInfo ci) {
        this.fellesopt$registered = true;
        TransientMemoryPool.registerFallbackInstance();
    }

    @Unique
    private boolean fellesopt$isCoreDsa() {
        int s = this.fellesopt$coreDsaState;
        if (s != 0) {
            return s > 0;
        }
        DirectStateAccess dsa = ((GlTransientMemoryAccessor) this).fellesopt$dsa();
        boolean core = dsa != null && "Core".equals(dsa.getClass().getSimpleName());
        this.fellesopt$coreDsaState = core ? 1 : -1;
        return core;
    }

    /**
     * @author FellesOptimizations
     * @reason Wait for in-flight GPU work and cleanly drain both 2-frame rotation slots on close.
     */
    @Unique
    private static void fellesopt$scatterRecords(long srcBase, long dstBase, int count, int recSize, int recStride) {
        if (recSize == 20) {
            for (int i = 0; i < count; i++) {
                long s = srcBase + (long) i * 20L;
                long d = dstBase + (long) i * recStride;
                MemoryUtil.memPutLong(d, MemoryUtil.memGetLong(s));
                MemoryUtil.memPutLong(d + 8L, MemoryUtil.memGetLong(s + 8L));
                MemoryUtil.memPutInt(d + 16L, MemoryUtil.memGetInt(s + 16L));
            }
        } else {
            for (int i = 0; i < count; i++) {
                MemoryUtil.memCopy(srcBase + (long) i * recSize, dstBase + (long) i * recStride, recSize);
            }
        }
    }

    @Overwrite(remap = false)
    public void close() {
        dev.felle.optimizations.render.gpu.GlStateCache.reset();
        if (this.fellesopt$registered) {
            this.fellesopt$registered = false;
            TransientMemoryPool.unregisterFallbackInstance();
        }
        GL33C.glFinish();
        for (int i = 0; i < this.fellesopt$rotations.length; i++) {
            Runnable r = this.fellesopt$rotations[i];
            if (r != null) {
                this.fellesopt$rotations[i] = null;
                r.run();
            }
        }
        this.blockAllocator.close();
    }

    /**
     * @author FellesOptimizations
     * @reason Delay block reuse by 2 frames matching GlCommandEncoder's 2-submit fence ring.
     */
    @Overwrite(remap = false)
    public void rotate() {
        int slot = this.fellesopt$slot;
        this.fellesopt$slot = slot ^ 1;
        Runnable old = this.fellesopt$rotations[slot];
        this.fellesopt$rotations[slot] = this.blockAllocator.rotate();
        if (old != null) {
            old.run();
        }
        TransientMemoryPool.recordFallbackRotation();
    }

    /**
     * @author FellesOptimizations
     * @reason Use bindless unsynchronized DSA range mapping on DSA GPUs while keeping zero-alloc GL 3.3 fallback.
     */
    @Overwrite(remap = false)
    public GpuBufferSlice uploadGpu(List<ByteBuffer> buffers, long alignment, int usage, long minSize, long stride) {
        TransientMemory self = (TransientMemory) (Object) this;
        int count = buffers.size();
        if (count == 1) {
            ByteBuffer single = buffers.get(0);
            int stridedCount = TransientMemoryPool.consumeStridedUploadCount();
            if (stridedCount > 1) {
                int recSize = TransientMemoryPool.stridedRecordSize();
                int recStride = TransientMemoryPool.stridedStride();
                if (recSize > 0 && recStride >= recSize
                        && (long) single.remaining() >= (long) stridedCount * recSize) {
                    long totalBytes = (long) (stridedCount - 1) * recStride + recSize;
                    long totalSize = Mth.roundToward(totalBytes, alignment);
                    GpuBufferSlice slice = self.allocateGpu(totalSize, alignment, usage);
                    int handle = ((GlBuffer) slice.buffer()).handle();
                    long srcBase = MemoryUtil.memAddress(single);
                    if (this.fellesopt$isCoreDsa()) {
                        long ptr = ARBDirectStateAccess.nglMapNamedBufferRange(handle, slice.offset(), totalBytes, MAP_FLAGS);
                        if (ptr != 0L) {
                            fellesopt$scatterRecords(srcBase, ptr, stridedCount, recSize, recStride);
                            ARBDirectStateAccess.glUnmapNamedBuffer(handle);
                        } else {
                            DirectStateAccess dsa = ((GlTransientMemoryAccessor) this).fellesopt$dsa();
                            long baseOff = slice.offset();
                            for (int i = 0; i < stridedCount; i++) {
                                ByteBuffer sub = MemoryUtil.memSlice(single, i * recSize, recSize);
                                dsa.bufferSubData(handle, baseOff + (long) i * recStride, sub, usage);
                            }
                        }
                        TransientMemoryPool.recordFallbackSubData();
                    } else {
                        int target = GlUtil.selectBufferBindTarget(usage);
                        GlStateManager._glBindBuffer(target, handle);
                        long ptr = GL33C.nglMapBufferRange(target, slice.offset(), totalBytes, MAP_FLAGS);
                        if (ptr != 0L) {
                            fellesopt$scatterRecords(srcBase, ptr, stridedCount, recSize, recStride);
                            GL33C.glUnmapBuffer(target);
                        }
                        GlStateManager._glBindBuffer(target, 0);
                    }
                    return slice;
                }
            }
            int rem = single.remaining();
            long totalSize = Mth.roundToward((long) rem, alignment);
            GpuBufferSlice slice = self.allocateGpu(totalSize, alignment, usage);
            if (rem > 0) {
                int handle = ((GlBuffer) slice.buffer()).handle();
                if (this.fellesopt$isCoreDsa()) {
                    long ptr = ARBDirectStateAccess.nglMapNamedBufferRange(handle, slice.offset(), rem, MAP_FLAGS);
                    if (ptr != 0L) {
                        MemoryUtil.memCopy(MemoryUtil.memAddress(single), ptr, rem);
                        ARBDirectStateAccess.glUnmapNamedBuffer(handle);
                    } else {
                        ((GlTransientMemoryAccessor) this).fellesopt$dsa().bufferSubData(handle, slice.offset(), single, usage);
                    }
                    TransientMemoryPool.recordFallbackSubData();
                } else {
                    int target = GlUtil.selectBufferBindTarget(usage);
                    GlStateManager._glBindBuffer(target, handle);
                    long ptr = GL33C.nglMapBufferRange(target, slice.offset(), rem, MAP_FLAGS);
                    if (ptr != 0L) {
                        MemoryUtil.memCopy(MemoryUtil.memAddress(single), ptr, rem);
                        GL33C.glUnmapBuffer(target);
                    }
                    GlStateManager._glBindBuffer(target, 0);
                }
            }
            return slice;
        }

        long totalSize = 0L;
        for (int i = 0; i < count; i++) {
            totalSize += buffers.get(i).remaining();
            totalSize = Mth.roundToward(totalSize, alignment);
        }
        GpuBufferSlice slice = self.allocateGpu(totalSize, alignment, usage);
        if (totalSize == 0L) {
            return slice;
        }
        int handle = ((GlBuffer) slice.buffer()).handle();
        if (this.fellesopt$isCoreDsa()) {
            long ptr = ARBDirectStateAccess.nglMapNamedBufferRange(handle, slice.offset(), totalSize, MAP_FLAGS);
            if (ptr != 0L) {
                long off = 0L;
                for (int i = 0; i < count; i++) {
                    ByteBuffer src = buffers.get(i);
                    int rem = src.remaining();
                    if (rem > 0) {
                        MemoryUtil.memCopy(MemoryUtil.memAddress(src), ptr + off, rem);
                        off += rem;
                    }
                    off = Mth.roundToward(off, alignment);
                }
                ARBDirectStateAccess.glUnmapNamedBuffer(handle);
            } else {
                DirectStateAccess dsa = ((GlTransientMemoryAccessor) this).fellesopt$dsa();
                long baseOffset = slice.offset();
                long off = 0L;
                for (int i = 0; i < count; i++) {
                    ByteBuffer src = buffers.get(i);
                    int rem = src.remaining();
                    if (rem > 0) {
                        dsa.bufferSubData(handle, baseOffset + off, src, usage);
                        off += rem;
                    }
                    off = Mth.roundToward(off, alignment);
                }
            }
            TransientMemoryPool.recordFallbackSubData();
        } else {
            int target = GlUtil.selectBufferBindTarget(usage);
            GlStateManager._glBindBuffer(target, handle);
            long ptr = GL33C.nglMapBufferRange(target, slice.offset(), totalSize, MAP_FLAGS);
            if (ptr != 0L) {
                long off = 0L;
                for (int i = 0; i < count; i++) {
                    ByteBuffer src = buffers.get(i);
                    int rem = src.remaining();
                    if (rem > 0) {
                        MemoryUtil.memCopy(MemoryUtil.memAddress(src), ptr + off, rem);
                        off += rem;
                    }
                    off = Mth.roundToward(off, alignment);
                }
                GL33C.glUnmapBuffer(target);
            }
            GlStateManager._glBindBuffer(target, 0);
        }
        return slice;
    }

    /**
     * @author FellesOptimizations
     * @reason Use bindless unsynchronized DSA range mapping and eliminate redundant buffer binds in multiUploadGpu.
     */
    @Overwrite(remap = false)
    public List<GpuBufferSlice> multiUploadGpu(List<ByteBuffer> buffers, long alignment, int usage) {
        TransientMemory self = (TransientMemory) (Object) this;
        int count = buffers.size();
        TransientMemoryPool.recordFallbackMultiUpload();
        if (count == 0) {
            return List.of();
        }
        boolean coreDsa = this.fellesopt$isCoreDsa();
        if (count == 1) {
            ByteBuffer buf = buffers.get(0);
            int rem = buf.remaining();
            GpuBufferSlice slice = self.allocateGpu(rem, alignment, usage);
            if (rem > 0) {
                int handle = ((GlBuffer) slice.buffer()).handle();
                if (coreDsa) {
                    long ptr = ARBDirectStateAccess.nglMapNamedBufferRange(handle, slice.offset(), rem, MAP_FLAGS);
                    if (ptr != 0L) {
                        MemoryUtil.memCopy(MemoryUtil.memAddress(buf), ptr, rem);
                        ARBDirectStateAccess.glUnmapNamedBuffer(handle);
                    } else {
                        ((GlTransientMemoryAccessor) this).fellesopt$dsa().bufferSubData(handle, slice.offset(), buf, usage);
                    }
                    TransientMemoryPool.recordFallbackSubData();
                } else {
                    int target = GlUtil.selectBufferBindTarget(usage);
                    GlStateManager._glBindBuffer(target, handle);
                    long ptr = GL33C.nglMapBufferRange(target, slice.offset(), rem, MAP_FLAGS);
                    if (ptr != 0L) {
                        MemoryUtil.memCopy(MemoryUtil.memAddress(buf), ptr, rem);
                        GL33C.glUnmapBuffer(target);
                    }
                    GlStateManager._glBindBuffer(target, 0);
                }
            }
            return List.of(slice);
        }

        ReferenceArrayList<GpuBufferSlice> result = new ReferenceArrayList<>(count);
        result.size(count);
        IntArrayList pending = new IntArrayList(count);
        for (int i = 0; i < count; i++) {
            pending.add(i);
        }
        pending.sort((IntComparator) (a, b) -> Integer.compare(buffers.get(a).remaining(), buffers.get(b).remaining()));

        int target = coreDsa ? 0 : GlUtil.selectBufferBindTarget(usage);
        int boundHandle = 0;

        while (!pending.isEmpty()) {
            boolean allocatedInCurrent = false;
            int chosenIdx = -1;
            for (int i = pending.size() - 1; i >= 0; i--) {
                int idx = pending.getInt(i);
                int rem = buffers.get(idx).remaining();
                if (this.blockAllocator.canAllocateInCurrentBlock(rem, alignment)) {
                    pending.removeInt(i);
                    chosenIdx = idx;
                    allocatedInCurrent = true;
                    break;
                }
            }
            if (!allocatedInCurrent) {
                chosenIdx = pending.popInt();
            }
            ByteBuffer buf = buffers.get(chosenIdx);
            int rem = buf.remaining();
            GpuBufferSlice slice = self.allocateGpu(rem, alignment, usage);
            result.set(chosenIdx, slice);
            if (rem > 0) {
                int handle = ((GlBuffer) slice.buffer()).handle();
                if (coreDsa) {
                    long ptr = ARBDirectStateAccess.nglMapNamedBufferRange(handle, slice.offset(), rem, MAP_FLAGS);
                    if (ptr != 0L) {
                        MemoryUtil.memCopy(MemoryUtil.memAddress(buf), ptr, rem);
                        ARBDirectStateAccess.glUnmapNamedBuffer(handle);
                    } else {
                        ((GlTransientMemoryAccessor) this).fellesopt$dsa().bufferSubData(handle, slice.offset(), buf, usage);
                    }
                    TransientMemoryPool.recordFallbackSubData();
                } else {
                    if (boundHandle != handle) {
                        GlStateManager._glBindBuffer(target, handle);
                        boundHandle = handle;
                    }
                    long ptr = GL33C.nglMapBufferRange(target, slice.offset(), rem, MAP_FLAGS);
                    if (ptr != 0L) {
                        MemoryUtil.memCopy(MemoryUtil.memAddress(buf), ptr, rem);
                        GL33C.glUnmapBuffer(target);
                    }
                }
            }
        }
        if (!coreDsa && boundHandle != 0) {
            GlStateManager._glBindBuffer(target, 0);
        }
        return result;
    }
}
