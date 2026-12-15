package dev.felle.optimizations.mixin.server.autosave;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.felle.optimizations.sim.DeferredAutosave;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Marks the countdown autosave in {@code tickServer} as the one save that may be spread over later ticks.
 *
 * <p>Ordinal 0 is the autosave taken as an empty server pauses: the levels stop ticking right after it, so nothing
 * deferred there would be written until a player returned.
 */
@Mixin(MinecraftServer.class)
abstract class PeriodicAutosaveMixin {
    @WrapOperation(method = "tickServer", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/server/MinecraftServer;autoSave()V", ordinal = 1))
    private void fellesopt$markPeriodicAutosave(MinecraftServer server, Operation<Void> original) {
        DeferredAutosave.enterPeriodic();
        try {
            original.call(server);
        } finally {
            DeferredAutosave.exitPeriodic();
        }
    }
}
