package dev.felle.optimizations.mixin.server.advancement;

import dev.felle.optimizations.sim.AdvancementTriggerIndex;
import net.minecraft.advancements.triggers.CriteriaTriggers;
import net.minecraft.advancements.triggers.RecipeUnlockedTrigger;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.crafting.RecipeHolder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Dispatches {@link CriteriaTriggers#RECIPE_UNLOCKED} through the player's O(1) recipe listener index.
 */
@Mixin(RecipeUnlockedTrigger.class)
public abstract class RecipeUnlockedTriggerMixin {
    @Inject(
            method = "trigger(Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/world/item/crafting/RecipeHolder;)V",
            at = @At("HEAD"),
            cancellable = true)
    private void fellesopt$indexedTrigger(ServerPlayer player, RecipeHolder<?> recipe, CallbackInfo ci) {
        Object self = this;
        if (self == CriteriaTriggers.RECIPE_UNLOCKED && self.getClass() == RecipeUnlockedTrigger.class) {
            ((AdvancementTriggerIndex.Indexed) player.getAdvancements()).fellesopt$triggerRecipeUnlocked(player, recipe);
            ci.cancel();
        }
    }
}
