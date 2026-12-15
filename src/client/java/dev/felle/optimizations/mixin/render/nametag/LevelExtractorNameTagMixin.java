package dev.felle.optimizations.mixin.render.nametag;

import dev.felle.optimizations.core.Features;
import dev.felle.optimizations.core.Setting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Drops name tags beyond {@code name_tag_max_distance} blocks (VISUAL tier, off by default). */
@Mixin(LevelExtractor.class)
public abstract class LevelExtractorNameTagMixin {
    @Unique private static long fellesopt$hidden;

    @Inject(method = "extractEntity", at = @At("RETURN"))
    private void fellesopt$nameTagDistance(Entity entity, float partialTickTime, CallbackInfoReturnable<EntityRenderState> cir) {
        if (!Features.NAME_TAG_DISTANCE.active()) return;
        EntityRenderState state = cir.getReturnValue();
        if (state == null || (state.nameTag == null && state.scoreText == null)) return;
        try {
            double limit = Setting.NAME_TAG_MAX_DISTANCE.get();
            if (Minecraft.getInstance().gameRenderer.mainCamera().position().distanceToSqr(entity.position()) <= limit * limit) return;
            state.nameTag = null;
            state.scoreText = null;
            fellesopt$hidden++;
        } catch (Throwable t) {
            Features.NAME_TAG_DISTANCE.fail("name tag distance", t);
        }
    }
}
