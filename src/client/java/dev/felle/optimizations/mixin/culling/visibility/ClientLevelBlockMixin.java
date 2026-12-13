package dev.felle.optimizations.mixin.culling.visibility;

import dev.felle.optimizations.visibility.Visibility;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Every client-side block change (server update or prediction) reaches {@code setBlocksDirty}. */
@Mixin(ClientLevel.class)
public abstract class ClientLevelBlockMixin {
    @Inject(method = "setBlocksDirty", at = @At("HEAD"))
    private void fellesopt$blockChanged(BlockPos pos, BlockState oldState, BlockState newState, CallbackInfo ci) {
        Visibility.onBlockChanged((ClientLevel) (Object) this, pos, oldState, newState);
    }
}
