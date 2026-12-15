package dev.felle.optimizations.mixin.render.particlelight;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.felle.optimizations.render.ParticleLightCache;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.Particle;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockAndLightGetter;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(Particle.class)
public abstract class ParticleLightMixin {
    @WrapOperation(method = "getLightCoords", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/util/LightCoordsUtil;getLightCoords(Lnet/minecraft/world/level/BlockAndLightGetter;Lnet/minecraft/core/BlockPos;)I"))
    private int fellesopt$light(BlockAndLightGetter level, BlockPos pos, Operation<Integer> original) {
        if (!(level instanceof ClientLevel world) || !ParticleLightCache.active(world)) return original.call(level, pos);
        long key = pos.asLong();
        int cached = ParticleLightCache.find(key);
        if (cached >= 0) return cached;
        int light = original.call(level, pos);
        ParticleLightCache.store(key, light);
        return light;
    }
}
