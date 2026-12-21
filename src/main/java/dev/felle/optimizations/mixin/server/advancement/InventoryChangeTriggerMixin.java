package dev.felle.optimizations.mixin.server.advancement;

import dev.felle.optimizations.sim.AdvancementTriggerIndex;
import net.minecraft.advancements.triggers.CriteriaTriggers;
import net.minecraft.advancements.triggers.InventoryChangeTrigger;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Dispatches {@link CriteriaTriggers#INVENTORY_CHANGED} through the player's O(1) item listener index.
 */
@Mixin(InventoryChangeTrigger.class)
public abstract class InventoryChangeTriggerMixin {
    @Inject(
            method = "trigger(Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/world/entity/player/Inventory;Lnet/minecraft/world/item/ItemStack;)V",
            at = @At("HEAD"),
            cancellable = true)
    private void fellesopt$indexedTrigger(ServerPlayer player, Inventory inventory, ItemStack stack, CallbackInfo ci) {
        Object self = this;
        if (self == CriteriaTriggers.INVENTORY_CHANGED && self.getClass() == InventoryChangeTrigger.class) {
            ((AdvancementTriggerIndex.Indexed) player.getAdvancements()).fellesopt$triggerInventoryChanged(player, inventory, stack);
            ci.cancel();
        }
    }
}
