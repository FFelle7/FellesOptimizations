package dev.felle.optimizations.mixin.server.advancement;

import dev.felle.optimizations.sim.EnterBlockMiss;
import net.minecraft.advancements.triggers.CriteriaTriggers;
import net.minecraft.advancements.triggers.EnterBlockTrigger;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(EnterBlockTrigger.class)
public abstract class EnterBlockMixin {
    @Inject(method="trigger(Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/world/level/block/state/BlockState;)V",
        at=@At("HEAD"), cancellable=true, require=1)
    private void fellesopt$skipMiss(ServerPlayer player, BlockState state, CallbackInfo ci) {
        var trigger=(EnterBlockTrigger)(Object)this;
        if (trigger==CriteriaTriggers.ENTER_BLOCK && trigger.getClass()==EnterBlockTrigger.class
                && player.level().getServer().isSameThread()) {
            var map=player.getAdvancements().getTriggerMapForType(trigger);
            if (map!=null && !map.isEmpty() && EnterBlockMiss.proven(map.values(),state)) {
                EnterBlockMiss.skipped.increment();
                ci.cancel();
                return;
            }
        }
        EnterBlockMiss.passthrough.increment();
    }
}
