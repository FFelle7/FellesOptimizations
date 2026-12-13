package dev.felle.optimizations.mixin.server.cowlight;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.felle.optimizations.sim.CowLightSectionSnapshot;
import dev.felle.optimizations.sim.CowLightStorageHost;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.chunk.DataLayer;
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
        ((CowLightStorageHost) this).fellesopt$markDirtyTopColumn(SectionPos.getZeroNode(sectionPos));
    }

    @Inject(method = "onNodeRemoved", at = @At("TAIL"))
    private void fellesopt$onSkyNodeRemoved(long sectionPos, CallbackInfo ci) {
        ((CowLightStorageHost) this).fellesopt$markDirtyTopColumn(SectionPos.getZeroNode(sectionPos));
    }

    @WrapMethod(method = "getLightValue(JZ)I")
    private int fellesopt$cowGetLightValue(long blockPos, boolean cached, Operation<Integer> original) {
        if (cached) {
            return original.call(blockPos, true);
        }
        CowLightSectionSnapshot snap = ((CowLightStorageHost) this).fellesopt$getVisibleSnapshot();
        if (snap == null) {
            return original.call(blockPos, false);
        }
        long sectionPos = SectionPos.blockToSection(blockPos);
        int y = SectionPos.y(sectionPos);
        long colKey = SectionPos.getZeroNode(sectionPos);
        CowLightSectionSnapshot.ColumnEntry col = snap.getColumn(colKey);
        int lowestY = snap.currentLowestY();
        int top = (col != null && col.hasTopSection) ? col.topSectionY : lowestY;
        if (top == lowestY || y >= top) {
            return 15;
        }
        DataLayer layer = col.getSection(y);
        if (layer == null) {
            blockPos = BlockPos.getFlatIndex(blockPos);
            while (layer == null) {
                y++;
                if (y >= top) {
                    return 15;
                }
                layer = col.getSection(y);
            }
        }
        return layer.get(
            SectionPos.sectionRelative(BlockPos.getX(blockPos)),
            SectionPos.sectionRelative(BlockPos.getY(blockPos)),
            SectionPos.sectionRelative(BlockPos.getZ(blockPos))
        );
    }
}
