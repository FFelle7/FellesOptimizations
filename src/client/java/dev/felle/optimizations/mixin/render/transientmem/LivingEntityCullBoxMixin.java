package dev.felle.optimizations.mixin.render.transientmem;

import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Replaces {@code ItemStack.is(Items.DRAGON_HEAD)} (which performs {@code isEmpty -> typeHolder ->
 * TypedInstance.is}) with a single reference equality {@code stack.getItem() == item} on the hot
 * per-entity per-frame culling path ({@code LivingEntityRenderer.getBoundingBoxForCulling}).
 */
@Mixin(LivingEntityRenderer.class)
public abstract class LivingEntityCullBoxMixin {
    @Redirect(
            method = "getBoundingBoxForCulling(Lnet/minecraft/world/entity/LivingEntity;F)Lnet/minecraft/world/phys/AABB;",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/item/ItemStack;is(Ljava/lang/Object;)Z"))
    private boolean fellesopt$fastDragonHeadCheck(ItemStack stack, Object item) {
        return stack.getItem() == item;
    }
}
