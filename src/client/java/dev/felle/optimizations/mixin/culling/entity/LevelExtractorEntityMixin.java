package dev.felle.optimizations.mixin.culling.entity;

import dev.felle.optimizations.culling.EntityCulling;
import dev.felle.optimizations.culling.HologramFastPath;
import dev.felle.optimizations.culling.NameTagOnly;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Entity occlusion culling at the extract stage. Vanilla's frustum and section checks run first; we only turn a
 * "visible" answer into "hidden" when the visibility service says the entity is behind solid blocks.
 */
@Mixin(LevelExtractor.class)
public abstract class LevelExtractorEntityMixin {
    @Inject(method = "extractVisibleEntities", at = @At("HEAD"))
    private void fellesopt$beginEntities(Camera camera, Frustum frustum, DeltaTracker deltaTracker, LevelRenderState output, CallbackInfo ci) {
        EntityCulling.beginFrame(camera);
    }

    @Inject(method = "extractVisibleEntities", at = @At("TAIL"))
    private void fellesopt$endEntities(Camera camera, Frustum frustum, DeltaTracker deltaTracker, LevelRenderState output, CallbackInfo ci) {
        EntityCulling.endFrame();
    }

    @Inject(method = "isEntityVisible", at = @At("RETURN"), cancellable = true)
    private void fellesopt$occlusionCull(Entity entity, Frustum frustum, double camX, double camY, double camZ, float partialTicks,
                                         long chunkFadeDuration, CallbackInfoReturnable<Boolean> cir) {
        if (cir.getReturnValueZ() && EntityCulling.decide(entity) == EntityCulling.Decision.CULL) cir.setReturnValue(false);
    }

    @Inject(method = "extractEntity", at = @At("RETURN"))
    private void fellesopt$markNameTagOnly(Entity entity, float partialTickTime, CallbackInfoReturnable<EntityRenderState> cir) {
        EntityCulling.recordDrawn(entity);
        EntityRenderState state = cir.getReturnValue();
        if (state instanceof NameTagOnly marker) {
            marker.fellesopt$setNameTagOnly(EntityCulling.nameTagOnly(entity) || HologramFastPath.applies(entity, state));
        }
    }
}
