package dev.felle.optimizations.mixin.render.transientmem;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.renderpearl.backend.opengl.DirectStateAccess;
import com.mojang.renderpearl.backend.opengl.GlBuffer;
import dev.felle.optimizations.render.gpu.TransientMemoryPool;
import java.nio.ByteBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Portable range-mapping optimization for non-persistent {@code GlBuffer$Direct} buffers
 * (used by {@code BufferStorage$Mutable} on portable paths, non-qualified NVIDIA configs, Intel Gen7,
 * and macOS GL 4.1).
 *
 * <p>Vanilla {@code GlBuffer$Direct.map(offset, length, read, write)} maps the entire buffer
 * {@code [0, size())} even when writing a small subrange (e.g., 64-256 B into a 16 KiB-1 MiB
 * {@code MappableRingBuffer}), forcing the OpenGL driver to flush the whole buffer on
 * {@code glUnmapBuffer}. On non-persistent write-only buffers, mapping only {@code [offset, length)}
 * eliminates redundant driver flushes without changing any GL flags or semantics.
 */
@Mixin(targets = "com.mojang.renderpearl.backend.opengl.GlBuffer$Direct", remap = false)
public abstract class GlBufferRangeMapMixin extends GlBuffer {
    @Unique private long fellesopt$mappedOffset;
    @Unique private long fellesopt$mappedLength;

    protected GlBufferRangeMapMixin(int usage, long size, int handle, boolean canPersistentMap) {
        super(usage, size, handle, canPersistentMap);
    }

    @WrapOperation(
            method = "map(JJZZ)Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice$MappedView;",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/mojang/renderpearl/backend/opengl/DirectStateAccess;mapBufferRange(IJJII)Ljava/nio/ByteBuffer;"),
            remap = false)
    private ByteBuffer fellesopt$mapRequestedRange(
            DirectStateAccess dsa, int handle, long mapOffset, long mapLength, int flags, int usage,
            Operation<ByteBuffer> original,
            @Local(argsOnly = true, ordinal = 0) long reqOffset,
            @Local(argsOnly = true, ordinal = 1) long reqLength,
            @Local(argsOnly = true, ordinal = 0) boolean reqRead,
            @Local(argsOnly = true, ordinal = 1) boolean reqWrite) {
        if (!this.canPersistentMap
                && !reqRead
                && reqWrite
                && (usage & 1) == 0
                && reqLength > 0L
                && (reqOffset > 0L || reqLength < mapLength)) {
            ByteBuffer mapped = original.call(dsa, handle, reqOffset, reqLength, flags, usage);
            if (mapped != null) {
                this.fellesopt$mappedOffset = reqOffset;
                this.fellesopt$mappedLength = reqLength;
                TransientMemoryPool.recordMutableRangeMap(mapLength - reqLength);
            } else {
                this.fellesopt$mappedOffset = 0L;
                this.fellesopt$mappedLength = 0L;
            }
            return mapped;
        }
        ByteBuffer mapped = original.call(dsa, handle, mapOffset, mapLength, flags, usage);
        this.fellesopt$mappedOffset = 0L;
        this.fellesopt$mappedLength = mapped != null ? mapLength : 0L;
        return mapped;
    }

    @WrapOperation(
            method = "map(JJZZ)Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice$MappedView;",
            at = @At(
                    value = "INVOKE",
                    target = "Lorg/lwjgl/system/MemoryUtil;memSlice(Ljava/nio/ByteBuffer;II)Ljava/nio/ByteBuffer;"),
            remap = false)
    private ByteBuffer fellesopt$sliceRelativeToMappedOffset(
            ByteBuffer mapped, int sliceOffset, int sliceLength, Operation<ByteBuffer> original) {
        long base = this.fellesopt$mappedOffset;
        long len = this.fellesopt$mappedLength;
        if (len > 0L && (sliceOffset < base || (long) sliceOffset + sliceLength > base + len)) {
            throw new IllegalStateException(
                    "Nested GlBuffer map [" + sliceOffset + ", " + ((long) sliceOffset + sliceLength)
                            + ") outside mapped subrange [" + base + ", " + (base + len) + ")");
        }
        return original.call(mapped, (int) ((long) sliceOffset - base), sliceLength);
    }

    @Inject(method = "unmap()V", at = @At("TAIL"), remap = false)
    private void fellesopt$clearMappedRange(CallbackInfo ci) {
        if (this.mappingRefCount == 0) {
            this.fellesopt$mappedOffset = 0L;
            this.fellesopt$mappedLength = 0L;
        }
    }
}
