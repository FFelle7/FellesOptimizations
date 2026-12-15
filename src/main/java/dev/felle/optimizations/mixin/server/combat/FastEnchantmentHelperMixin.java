package dev.felle.optimizations.mixin.server.combat;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/**
 * Allocation-free fast paths for {@link EnchantmentHelper#runIterationOnEquipment} and
 * {@link EnchantmentHelper#runIterationOnItem}.
 */
@Mixin(EnchantmentHelper.class)
public abstract class FastEnchantmentHelperMixin {
    @Unique
    private static final EquipmentSlot[] FELLESOPT_SLOTS = EquipmentSlot.values();

    @WrapMethod(method = "runIterationOnEquipment(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/item/enchantment/EnchantmentHelper$EnchantmentInSlotVisitor;)V")
    private static void fellesopt$fastRunIterationOnEquipment(
        LivingEntity entity, EnchantmentHelper.EnchantmentInSlotVisitor visitor, Operation<Void> original
    ) {
        if (dev.felle.optimizations.core.WorkloadCounters.DETAIL)
            dev.felle.optimizations.core.WorkloadCounters.ENCHANTMENT_ITERATIONS.increment();
        for (int i = 0; i < FELLESOPT_SLOTS.length; i++) {
            EquipmentSlot slot = FELLESOPT_SLOTS[i];
            ItemStack stack = entity.getItemBySlot(slot);
            if (!stack.isEmpty()) {
                EnchantmentHelper.runIterationOnItem(stack, slot, entity, visitor);
            }
        }
    }

    @WrapMethod(method = "runIterationOnItem(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/enchantment/EnchantmentHelper$EnchantmentVisitor;)V")
    private static void fellesopt$fastRunIterationOnItem(
        ItemStack stack, EnchantmentHelper.EnchantmentVisitor visitor, Operation<Void> original
    ) {
        if (stack.isEmpty()) {
            return;
        }
        ItemEnchantments enchantments = stack.get(DataComponents.ENCHANTMENTS);
        if (enchantments == null || enchantments.isEmpty()) {
            return;
        }
        original.call(stack, visitor);
    }
}
