package dev.felle.optimizations.mixin.server.combat;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import java.util.List;
import dev.felle.optimizations.core.WorkloadCounters;
import dev.felle.optimizations.sim.EnchantmentSlots;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.enchantment.EnchantedItemInUse;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentEffectComponents;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/**
 * Vanilla {@code Enchantment.tick} builds a loot context for every enchantment on every equipped item every tick and
 * then walks its tick effects, which almost no enchantment has. Building the context draws no random numbers and has no
 * other effect, so it is skipped when there is nothing to walk.
 */
@Mixin(Enchantment.class)
public abstract class EnchantmentTickMixin {
    @Shadow public abstract <T> List<T> getEffects(DataComponentType<List<T>> type);

    @Shadow public abstract Enchantment.EnchantmentDefinition definition();

    // Same opt-in and Lithium exclusion as the equipment iteration hook.
    @WrapMethod(method = "matchingSlot(Lnet/minecraft/world/entity/EquipmentSlot;)Z")
    private boolean fellesopt$matchingSlot(EquipmentSlot slot, Operation<Boolean> original) {
        var groups = definition().slots();
        if (!EnchantmentSlots.supported(groups)) {
            if (WorkloadCounters.DETAIL) WorkloadCounters.SLOT_FALLBACKS.increment();
            return original.call(slot);
        }
        if (WorkloadCounters.DETAIL) WorkloadCounters.SLOT_MATCHES.increment();
        return EnchantmentSlots.matches(groups, slot);
    }

    @WrapMethod(method = "tick")
    private void fellesopt$onlyWithTickEffects(ServerLevel level, int enchantmentLevel, EnchantedItemInUse item,
                                               Entity entity, Operation<Void> original) {
        if (!getEffects(EnchantmentEffectComponents.TICK).isEmpty()) {
            original.call(level, enchantmentLevel, item, entity);
        }
    }
}
