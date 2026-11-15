package dev.felle.optimizations.mixin.core.diag;

import dev.felle.optimizations.diag.FrameClock;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** One call per rendered frame, for frame-time statistics. */
@Mixin(Minecraft.class)
public abstract class MinecraftFrameMixin {
    @Inject(method = "runTick", at = @At("TAIL"))
    private void fellesopt$frameEnd(boolean advanceGameTime, CallbackInfo ci) {
        FrameClock.onFrame();
    }
}
