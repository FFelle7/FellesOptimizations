package dev.felle.optimizations.mixin.render.faranim;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.felle.optimizations.render.DistantAnimation;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Distant entities reuse last frame's render state every other frame (VISUAL tier, off by default). */
@Mixin(LevelExtractor.class)
public abstract class LevelExtractorAnimationMixin {
    @Inject(method = "extractVisibleEntities", at = @At("HEAD"))
    private void fellesopt$animationFrame(Camera camera, Frustum frustum, DeltaTracker deltaTracker, LevelRenderState output, CallbackInfo ci) {
        DistantAnimation.beginFrame(camera);
    }

    @WrapOperation(method = "extractEntity", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/renderer/entity/EntityRenderDispatcher;extractEntity(Lnet/minecraft/world/entity/Entity;F)Lnet/minecraft/client/renderer/entity/state/EntityRenderState;"))
    private EntityRenderState fellesopt$halfRate(EntityRenderDispatcher dispatcher, Entity entity, float partialTicks,
                                                 Operation<EntityRenderState> original) {
        return DistantAnimation.extract(dispatcher, entity, partialTicks, original);
    }
}
