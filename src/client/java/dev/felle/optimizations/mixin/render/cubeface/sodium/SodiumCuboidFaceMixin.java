package dev.felle.optimizations.mixin.render.cubeface.sodium;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import dev.felle.optimizations.render.CubeCulling;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Sodium writes each cuboid face its model asks for ({@code ModelCuboid.shouldDrawFace}); this also drops the faces
 * our mask marked as pointing away from the camera. Outside our wrapper the mask allows every face.
 * Applied only when Sodium is installed (the {@code .sodium.} package rule in the mixin gate).
 */
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.immediate.model.ModelCuboid", remap = false)
public abstract class SodiumCuboidFaceMixin {
    @ModifyReturnValue(method = "shouldDrawFace(I)Z", at = @At("RETURN"), remap = false)
    private boolean fellesopt$skipBackFace(boolean allowed, int face) {
        return allowed && (CubeCulling.faceMask & (1 << face)) != 0;
    }
}
