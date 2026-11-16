package dev.felle.optimizations.mixin.render.itemlod;

import dev.felle.optimizations.render.DroppedItemLod;
import net.minecraft.client.renderer.entity.ItemEntityRenderer;
import net.minecraft.client.renderer.entity.state.ItemEntityRenderState;
import net.minecraft.world.entity.item.ItemEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Far dropped stacks draw a single item model (VISUAL tier, off by default). */
@Mixin(ItemEntityRenderer.class)
public abstract class ItemEntityRendererLodMixin {
    @Inject(method = "extractRenderState(Lnet/minecraft/world/entity/item/ItemEntity;Lnet/minecraft/client/renderer/entity/state/ItemEntityRenderState;F)V",
        at = @At("TAIL"))
    private void fellesopt$lod(ItemEntity entity, ItemEntityRenderState state, float partialTicks, CallbackInfo ci) {
        DroppedItemLod.apply(entity, state);
    }
}
