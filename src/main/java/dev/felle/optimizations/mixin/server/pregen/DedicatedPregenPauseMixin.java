package dev.felle.optimizations.mixin.server.pregen;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import dev.felle.optimizations.sim.Pregen;
import net.minecraft.server.dedicated.DedicatedServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(DedicatedServer.class)
public abstract class DedicatedPregenPauseMixin {
    @ModifyReturnValue(method = "pauseWhenEmptySeconds", at = @At("RETURN"))
    private int fellesopt$allowPregenTick(int seconds) {
        return Pregen.running((DedicatedServer) (Object) this) ? 0 : seconds;
    }
}
