package dev.felle.optimizations.mixin.culling.budget;

import dev.felle.optimizations.culling.EntityBudget;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Entity budget at the extract stage: only turns vanilla's "visible" into "hidden". */
@Mixin(LevelExtractor.class)
public abstract class LevelExtractorBudgetMixin {
    @Inject(method = "extractVisibleEntities", at = @At("HEAD"))
    private void fellesopt$budgetBegin(Camera camera, Frustum frustum, DeltaTracker deltaTracker, LevelRenderState output, CallbackInfo ci) {
        EntityBudget.beginFrame(camera, frustum);
    }

    @Inject(method = "extractVisibleEntities", at = @At("TAIL"))
    private void fellesopt$budgetEnd(Camera camera, Frustum frustum, DeltaTracker deltaTracker, LevelRenderState output, CallbackInfo ci) {
        EntityBudget.endFrame();
    }

    @Inject(method = "isEntityVisible", at = @At("RETURN"), cancellable = true)
    private void fellesopt$budget(Entity entity, Frustum frustum, double camX, double camY, double camZ, float partialTicks,
                                  long chunkFadeDuration, CallbackInfoReturnable<Boolean> cir) {
        if (cir.getReturnValueZ() && EntityBudget.overBudget(entity)) cir.setReturnValue(false);
    }
}
