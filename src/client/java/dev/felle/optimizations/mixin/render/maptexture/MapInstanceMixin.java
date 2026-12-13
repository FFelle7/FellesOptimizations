package dev.felle.optimizations.mixin.render.maptexture;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.platform.NativeImage;
import dev.felle.optimizations.core.Features;
import dev.felle.optimizations.render.MapColorMirror;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = "net.minecraft.client.resources.MapTextureManager$MapInstance")
public abstract class MapInstanceMixin {
    @Shadow private MapItemSavedData data;
    @Shadow @Final private DynamicTexture texture;
    @Shadow private boolean requiresUpload;
    // An opaque token cannot retain a closed texture or map through the LRU.
    @Unique private final Object fellesopt$mirrorKey = new Object();

    @WrapMethod(method = "updateTextureIfNeeded")
    private void fellesopt$convertChanges(Operation<Void> original) {
        if (!requiresUpload) {
            original.call();
            return;
        }
        if (!Features.MAP_COLOR_UPDATES.active()) {
            MapColorMirror.remove(fellesopt$mirrorKey);
            original.call();
            return;
        }
        NativeImage pixels = texture.getPixels();
        byte[] previous = MapColorMirror.previous(fellesopt$mirrorKey, pixels);
        if (previous == null || data.colors.length != MapColorMirror.PIXELS
                || pixels.getWidth()!=128 || pixels.getHeight()!=128) {
            MapColorMirror.remove(fellesopt$mirrorKey);
            original.call();
            if (!requiresUpload && pixels!=null && texture.getPixels()==pixels && pixels.getWidth()==128
                && pixels.getHeight()==128 && data.colors.length == MapColorMirror.PIXELS) {
                MapColorMirror.remember(fellesopt$mirrorKey, pixels, data.colors);
                MapColorMirror.recordUpload(MapColorMirror.PIXELS);
            }
            return;
        }

        MapColorMirror.update(fellesopt$mirrorKey, previous, data.colors, pixels::setPixel, texture::upload);
        requiresUpload = false;
    }

    @Inject(method = "replaceMapData", at = @At("HEAD"))
    private void fellesopt$onReplacement(MapItemSavedData replacement, CallbackInfo ci) {
        if (data != replacement) MapColorMirror.remove(fellesopt$mirrorKey);
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void fellesopt$onClose(CallbackInfo ci) {
        MapColorMirror.remove(fellesopt$mirrorKey);
    }
}
