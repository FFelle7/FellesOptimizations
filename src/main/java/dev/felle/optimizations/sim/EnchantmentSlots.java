package dev.felle.optimizations.sim;

import com.google.common.collect.ImmutableList;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.EquipmentSlotGroup;

/** Evaluates the definition's current groups in order. Never cache data-pack definitions. */
public final class EnchantmentSlots {
    private EnchantmentSlots() {}
    private static final Class<?> SMALL = List.of(1).getClass();
    private static final Class<?> MANY = List.of().getClass();

    public static boolean supported(List<EquipmentSlotGroup> groups) {
        Class<?> type = groups.getClass();
        return type == SMALL || type == MANY || type == ArrayList.class || groups instanceof ImmutableList<?>;
    }

    public static boolean matches(List<EquipmentSlotGroup> groups, EquipmentSlot slot) {
        for (int i = 0, n = groups.size(); i < n; i++) {
            if (groups.get(i).test(slot)) return true;
        }
        return false;
    }
}
