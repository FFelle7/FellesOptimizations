package dev.felle.neutral.mixin;

import dev.felle.neutral.NeutralCrowd;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
public abstract class FrameMixin {
    @Inject(method = "runTick", at = @At("TAIL"))
    private void neutral$measureFrame(boolean advanceGameTime, CallbackInfo ci) {
        NeutralCrowd.frameEnd((Minecraft) (Object) this);
    }
}
