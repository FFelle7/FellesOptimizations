package dev.felle.optimizations.mixin.culling.blockentity;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.felle.optimizations.culling.BlockEntityCulling;
import net.minecraft.client.Camera;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(LevelExtractor.class)
public abstract class LevelExtractorBlockEntityMixin {
    // Wrap the call, so Sodium cancelling/replacing the callee still stays inside our frame boundaries.
    @WrapOperation(method = "extract", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/extract/LevelExtractor;extractVisibleBlockEntities(Lnet/minecraft/client/Camera;FLnet/minecraft/client/renderer/state/level/LevelRenderState;)V"))
    private void fellesopt$blockEntityFrame(LevelExtractor extractor, Camera camera, float partialTicks,
                                           LevelRenderState state, Operation<Void> original) {
        BlockEntityCulling.beginFrame(camera);
        try {
            original.call(extractor, camera, partialTicks, state);
        } finally {
            BlockEntityCulling.endFrame();
        }
    }
}
