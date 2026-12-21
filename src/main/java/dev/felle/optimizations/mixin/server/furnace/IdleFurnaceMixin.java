package dev.felle.optimizations.mixin.server.furnace;

import dev.felle.optimizations.core.Features;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.FurnaceBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(AbstractFurnaceBlockEntity.class)
public abstract class IdleFurnaceMixin {
    @Shadow private int litTimeRemaining;
    @Shadow private int cookingTimer;
    @Shadow protected NonNullList<ItemStack> items;

    @Inject(method = "serverTick", at = @At("HEAD"), cancellable = true)
    private static void fellesopt$skipIdle(ServerLevel level, BlockPos pos, BlockState state,
                                          AbstractFurnaceBlockEntity furnace, CallbackInfo ci) {
        if (!Features.IDLE_FURNACE.active() || furnace.getClass() != FurnaceBlockEntity.class) return;
        IdleFurnaceMixin fields = (IdleFurnaceMixin) (Object) furnace;
        if (fields.litTimeRemaining == 0 && fields.cookingTimer == 0
            && !state.getValue(net.minecraft.world.level.block.AbstractFurnaceBlock.LIT)
            && (fields.items.get(0).isEmpty() || fields.items.get(1).isEmpty())) {
            ci.cancel();
        }
    }
}
