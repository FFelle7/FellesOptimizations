package dev.felle.optimizations.mixin.server.cowlight;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.felle.optimizations.sim.CowLightSectionSnapshot;
import dev.felle.optimizations.sim.CowLightStorageHost;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.lighting.SkyLightSectionStorage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Tracks sky {@code topSections} updates and serves wait-free COW snapshot lookups for
 * {@link SkyLightSectionStorage#getLightValue(long, boolean)} when {@code cached == false}.
 */
@Mixin(SkyLightSectionStorage.class)
public abstract class SkyLightSectionStorageCowMixin {
    @Inject(method = "onNodeAdded", at = @At("TAIL"))
    private void fellesopt$onSkyNodeAdded(long sectionPos, CallbackInfo ci) {
        if (this instanceof CowLightStorageHost host) host.fellesopt$markDirtyTopColumn(SectionPos.getZeroNode(sectionPos));
    }

    @Inject(method = "onNodeRemoved", at = @At("TAIL"))
    private void fellesopt$onSkyNodeRemoved(long sectionPos, CallbackInfo ci) {
        if (this instanceof CowLightStorageHost host) host.fellesopt$markDirtyTopColumn(SectionPos.getZeroNode(sectionPos));
    }

    @WrapMethod(method = "getLightValue(JZ)I")
    private int fellesopt$cowGetLightValue(long blockPos, boolean cached, Operation<Integer> original) {
        if (cached || !(this instanceof CowLightStorageHost host)) {
            return original.call(blockPos, cached);
        }
        CowLightSectionSnapshot snap = host.fellesopt$getVisibleSnapshot();
        if (snap == null) {
            return original.call(blockPos, false);
        }
        return snap.getVisibleSkyLight(blockPos);
    }
}
