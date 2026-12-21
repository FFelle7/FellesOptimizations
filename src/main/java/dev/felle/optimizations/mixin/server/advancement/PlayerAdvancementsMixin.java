package dev.felle.optimizations.mixin.server.advancement;

import dev.felle.optimizations.sim.AdvancementTriggerIndex;
import java.util.Map;
import net.minecraft.advancements.CriterionTriggerInstance;
import net.minecraft.advancements.triggers.CriteriaTriggers;
import net.minecraft.advancements.triggers.Criterion;
import net.minecraft.advancements.triggers.CriterionTrigger;
import net.minecraft.advancements.triggers.InventoryChangeTrigger;
import net.minecraft.advancements.triggers.RecipeUnlockedTrigger;
import net.minecraft.server.PlayerAdvancements;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeHolder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Maintains lazily built, incrementally updated O(1) lookup indexes for {@link CriteriaTriggers#RECIPE_UNLOCKED}
 * and {@link CriteriaTriggers#INVENTORY_CHANGED} listeners on each {@link PlayerAdvancements}.
 */
@Mixin(PlayerAdvancements.class)
public abstract class PlayerAdvancementsMixin implements AdvancementTriggerIndex.Indexed {
    @Shadow
    public abstract <T extends CriterionTriggerInstance> Map<PlayerAdvancements.TriggerInstanceKey, T> getTriggerMapForType(
            CriterionTrigger<T> trigger);

    @Unique private AdvancementTriggerIndex.RecipeIndex fellesopt$recipeIndex;
    @Unique private AdvancementTriggerIndex.InventoryIndex fellesopt$inventoryIndex;

    @Inject(method = "clearTriggers", at = @At("HEAD"))
    private void fellesopt$onClearTriggers(CallbackInfo ci) {
        this.fellesopt$recipeIndex = null;
        this.fellesopt$inventoryIndex = null;
    }

    @Inject(method = "addListener", at = @At("HEAD"))
    private <T extends CriterionTriggerInstance> void fellesopt$onAddListener(
            Criterion<T> criterion, PlayerAdvancements.TriggerInstanceKey key, CallbackInfo ci) {
        CriterionTrigger<T> trigger = criterion.trigger();
        if (trigger == CriteriaTriggers.RECIPE_UNLOCKED) {
            this.fellesopt$recipeIndex = null;
        } else if (trigger == CriteriaTriggers.INVENTORY_CHANGED) {
            this.fellesopt$inventoryIndex = null;
        }
    }

    @Inject(method = "removeListener", at = @At("HEAD"))
    private <T extends CriterionTriggerInstance> void fellesopt$onRemoveListener(
            CriterionTrigger<T> trigger, PlayerAdvancements.TriggerInstanceKey key, CallbackInfo ci) {
        if (trigger == CriteriaTriggers.RECIPE_UNLOCKED) {
            AdvancementTriggerIndex.RecipeIndex idx = this.fellesopt$recipeIndex;
            if (idx != null) {
                Map<PlayerAdvancements.TriggerInstanceKey, RecipeUnlockedTrigger.TriggerInstance> map =
                        this.getTriggerMapForType(CriteriaTriggers.RECIPE_UNLOCKED);
                if (map == null || idx.expectedSize != map.size()) {
                    this.fellesopt$recipeIndex = null;
                } else {
                    RecipeUnlockedTrigger.TriggerInstance old = map.get(key);
                    if (old != null) {
                        idx.remove(key, old);
                    }
                }
            }
        } else if (trigger == CriteriaTriggers.INVENTORY_CHANGED) {
            AdvancementTriggerIndex.InventoryIndex idx = this.fellesopt$inventoryIndex;
            if (idx != null) {
                Map<PlayerAdvancements.TriggerInstanceKey, InventoryChangeTrigger.TriggerInstance> map =
                        this.getTriggerMapForType(CriteriaTriggers.INVENTORY_CHANGED);
                if (map == null || idx.expectedSize != map.size()) {
                    this.fellesopt$inventoryIndex = null;
                } else {
                    InventoryChangeTrigger.TriggerInstance old = map.get(key);
                    if (old != null) {
                        idx.remove(key, old);
                    }
                }
            }
        }
    }

    @Override
    public void fellesopt$triggerRecipeUnlocked(ServerPlayer player, RecipeHolder<?> recipe) {
        Map<PlayerAdvancements.TriggerInstanceKey, RecipeUnlockedTrigger.TriggerInstance> map =
                this.getTriggerMapForType(CriteriaTriggers.RECIPE_UNLOCKED);
        if (map == null || map.isEmpty()) {
            return;
        }
        AdvancementTriggerIndex.RecipeIndex idx = this.fellesopt$recipeIndex;
        if (idx == null || idx.expectedSize != map.size()) {
            idx = AdvancementTriggerIndex.RecipeIndex.build(map);
            this.fellesopt$recipeIndex = idx;
        }
        idx.dispatch((PlayerAdvancements) (Object) this, player, recipe);
    }

    @Override
    public void fellesopt$triggerInventoryChanged(ServerPlayer player, Inventory inventory, ItemStack stack) {
        Map<PlayerAdvancements.TriggerInstanceKey, InventoryChangeTrigger.TriggerInstance> map =
                this.getTriggerMapForType(CriteriaTriggers.INVENTORY_CHANGED);
        if (map == null || map.isEmpty()) {
            return;
        }
        AdvancementTriggerIndex.InventoryIndex idx = this.fellesopt$inventoryIndex;
        if (idx == null || idx.expectedSize != map.size()) {
            idx = AdvancementTriggerIndex.InventoryIndex.build(map);
            this.fellesopt$inventoryIndex = idx;
        }
        idx.dispatch((PlayerAdvancements) (Object) this, player, inventory, stack);
    }
}
