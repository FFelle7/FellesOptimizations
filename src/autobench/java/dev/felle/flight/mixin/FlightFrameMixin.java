package dev.felle.flight.mixin;

import dev.felle.optimizations.diag.FlightFloor;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
public abstract class FlightFrameMixin {
    @Inject(method = "runTick", at = @At("TAIL"))
    private void felleslab$floor(boolean advanceGameTime, CallbackInfo ci) {
        FlightFloor.frame((Minecraft) (Object) this);
    }
}
