package dev.felle.optimizations.mixin.render.storage;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalIntRef;
import dev.felle.optimizations.render.gpu.DeviceStorage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Guards {@code GlTransientMemory$PersistentMapping.allocateGlBlock} against null persistent
 * mappings without relying on fragile bytecode local-slot indices.
 */
@Mixin(targets = "com.mojang.renderpearl.backend.opengl.GlTransientMemory$PersistentMapping", remap = false)
abstract class StorageMapMixin {
    @ModifyExpressionValue(method = "allocateGlBlock", require = 1, allow = 1,
            at = @At(value = "INVOKE",
                    target = "Lcom/mojang/renderpearl/backend/opengl/DirectStateAccess;createBuffer()I"))
    private int fellesopt$captureBufferHandle(int handle, @Share("bufferHandle") LocalIntRef handleRef) {
        handleRef.set(handle);
        return handle;
    }

    @ModifyExpressionValue(method = "allocateGlBlock", require = 1, allow = 1,
            at = @At(value = "INVOKE", target = "Lorg/lwjgl/opengl/GL33C;nglMapBufferRange(IJJI)J"))
    private long fellesopt$checkStorageMap(long address, @Share("bufferHandle") LocalIntRef handleRef) {
        if (address == 0L) DeviceStorage.nullMapping(handleRef.get());
        return address;
    }
}
