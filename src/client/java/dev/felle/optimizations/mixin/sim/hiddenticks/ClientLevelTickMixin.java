package dev.felle.optimizations.mixin.sim.hiddenticks;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import dev.felle.optimizations.sim.HiddenEntityTicks;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Wraps only {@code entity.tick()} inside {@code tickNonPassenger}: {@code commonTick()} (old position, interpolation,
 * tick count) and passenger ticking still run every tick.
 */
@Mixin(ClientLevel.class)
public abstract class ClientLevelTickMixin {
    @WrapWithCondition(method = "tickNonPassenger", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;tick()V"))
    private boolean fellesopt$throttleHiddenTick(Entity entity) {
        return !HiddenEntityTicks.skipTick(entity);
    }
}
