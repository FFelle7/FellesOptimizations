package dev.felle.neutral.mixin;

import com.mojang.blaze3d.platform.Window;
import org.lwjgl.sdl.SDLVideo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/** Correctness runs only. Retain the real GL context without taking focus from a running game. */
@Mixin(Window.class)
abstract class BackgroundWindowMixin {
    @ModifyArg(method = "createWindow", index = 3, at = @At(value = "INVOKE",
        target = "Lcom/mojang/renderpearl/api/device/GpuBackend;createWindow(Ljava/lang/String;IIJ)J"))
    private long neutral$visibility(long flags) {
        return Boolean.getBoolean("fellesopt.neutralBackground") ? flags | SDLVideo.SDL_WINDOW_HIDDEN : flags;
    }
}
