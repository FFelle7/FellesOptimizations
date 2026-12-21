package dev.felle.optimizations.mixin.server.advancement;

import net.minecraft.advancements.triggers.RecipeUnlockedTrigger;
import net.minecraft.core.HolderSet;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;

/**
 * Replaces {@code this.recipes.stream().anyMatch(h -> h.is(recipe.id()))} with an allocation-free
 * indexed loop over {@link HolderSet}.
 */
@Mixin(RecipeUnlockedTrigger.TriggerInstance.class)
public abstract class RecipeUnlockedTriggerInstanceMixin {
    @Shadow @Final private HolderSet<Recipe<?>> recipes;

    /**
     * @author FellesOptimizations
     * @reason Avoid Stream + lambda allocation per recipe unlock check.
     */
    @Overwrite
    public boolean matches(RecipeHolder<?> recipe) {
        ResourceKey<Recipe<?>> id = recipe.id();
        HolderSet<Recipe<?>> set = this.recipes;
        for (int i = 0, n = set.size(); i < n; i++) {
            if (set.get(i).is(id)) {
                return true;
            }
        }
        return false;
    }
}
