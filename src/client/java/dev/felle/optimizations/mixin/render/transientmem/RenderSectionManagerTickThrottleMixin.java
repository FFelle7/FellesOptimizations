package dev.felle.optimizations.mixin.render.transientmem;

import dev.felle.optimizations.render.gpu.TransientMemoryPool;
import dev.felle.optimizations.sim.ClientTicks;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Avoids walking every visible Sodium chunk region's animated-sprite arrays 500-1000 times per
 * second when {@code TextureAtlas.cycleAnimationFrames()} only consumes active flags at 20 TPS.
 *
 * <p>Runs once per client tick ({@link ClientTicks#now()}); {@code RenderSectionManager} is
 * instantiated per world/reload, so world transitions and reloads always start unthrottled.
 */
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.RenderSectionManager", remap = false)
public abstract class RenderSectionManagerTickThrottleMixin {
    @Unique private int fellesopt$lastSpriteTick = Integer.MIN_VALUE;

    @Inject(method = "tickVisibleRenders()V", at = @At("HEAD"), cancellable = true, remap = false)
    private void fellesopt$throttleSpriteTicks(CallbackInfo ci) {
        int tick = ClientTicks.now();
        if (tick == this.fellesopt$lastSpriteTick) {
            TransientMemoryPool.recordSpriteTickSkipped();
            ci.cancel();
            return;
        }
        this.fellesopt$lastSpriteTick = tick;
        TransientMemoryPool.recordSpriteTickRan();
    }
}
