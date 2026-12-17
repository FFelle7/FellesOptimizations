package dev.felle.optimizations.mixin.render.storage;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import dev.felle.optimizations.render.gpu.DeviceStorage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = "com.mojang.renderpearl.backend.opengl.GlDevice", remap = false)
abstract class DeviceStorageMixin {
    @ModifyArg(method = "<init>", index = 2, require = 1, allow = 1,
            at = @At(value = "INVOKE", target = "Lcom/mojang/renderpearl/backend/opengl/BufferStorage;create(Lorg/lwjgl/opengl/GLCapabilities;Ljava/util/Set;Z)Lcom/mojang/renderpearl/backend/opengl/BufferStorage;"))
    private boolean fellesopt$storageExclusion(boolean excluded) {
        return DeviceStorage.select(excluded, this);
    }

    @ModifyExpressionValue(method = "close()V", require = 1, allow = 1,
            at = @At(value = "INVOKE", target = "Lorg/lwjgl/sdl/SDLVideo;SDL_GL_DestroyContext(J)Z"))
    private boolean fellesopt$contextDestroyed(boolean success) {
        DeviceStorage.contextDestroyed(this, success);
        return success;
    }

    @Inject(method = "close()V", at = @At("RETURN"), require = 1, allow = 1)
    private void fellesopt$deviceClosed(CallbackInfo ci) {
        DeviceStorage.deviceClosed(this);
    }
}
