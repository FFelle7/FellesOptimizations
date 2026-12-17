package dev.felle.optimizations.mixin.render.storage;

import com.mojang.renderpearl.backend.opengl.GlTransientMemory;
import dev.felle.optimizations.render.gpu.DeviceStorage;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = "com.mojang.renderpearl.backend.opengl.GlCommandEncoder", remap = false)
abstract class StorageEncoderMixin {
    @Shadow @Final private GlTransientMemory transientMemory;

    @Inject(method = "<init>(Lcom/mojang/renderpearl/backend/opengl/GlDevice;)V",
            at = @At("RETURN"), require = 1, allow = 1)
    private void fellesopt$observeStorage(CallbackInfo ci) {
        DeviceStorage.encoder(transientMemory);
    }
}
