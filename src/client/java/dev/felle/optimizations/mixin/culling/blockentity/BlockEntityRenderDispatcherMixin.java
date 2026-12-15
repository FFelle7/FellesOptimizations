package dev.felle.optimizations.mixin.culling.blockentity;

import dev.felle.optimizations.culling.BlockEntityCulling;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(BlockEntityRenderDispatcher.class)
public abstract class BlockEntityRenderDispatcherMixin {
    @Inject(method = "tryExtractRenderState", at = @At("HEAD"), cancellable = true)
    private void fellesopt$cull(BlockEntity entity, float partialTicks, ModelFeatureRenderer.CrumblingOverlay breaking,
                                boolean global, CallbackInfoReturnable<BlockEntityRenderState> cir) {
        if (BlockEntityCulling.shouldCull((BlockEntityRenderDispatcher) (Object) this, entity, breaking, global)) cir.setReturnValue(null);
    }
}
