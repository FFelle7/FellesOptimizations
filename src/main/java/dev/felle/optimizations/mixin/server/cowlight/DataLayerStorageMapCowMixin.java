package dev.felle.optimizations.mixin.server.cowlight;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.felle.optimizations.sim.CowDataLayerStorageMap;
import dev.felle.optimizations.sim.CowLightSectionSnapshot;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.lighting.DataLayerStorageMap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Tracks section mutations on {@code updatingSectionData} and serves wait-free COW snapshot reads on
 * {@code visibleSectionData}.
 *
 * <p>Uses {@code @WrapMethod} on hot read paths ({@code getLayer}, {@code hasLayer}) instead of cancellable
 * {@code @Inject} to eliminate {@code CallbackInfoReturnable} allocation under Lunar's Ichor/Mixin runtime
 * (measured at 3,596 MiB / 8.10% of all client allocations in Actual Lunar JFR before this fix).
 */
@Mixin(DataLayerStorageMap.class)
public abstract class DataLayerStorageMapCowMixin implements CowDataLayerStorageMap {
    @Unique
    private LongSet fellesopt$dirtySections;

    @Unique
    private boolean fellesopt$isVisibleCow;

    @Unique
    private volatile CowLightSectionSnapshot fellesopt$cowSnapshot;

    @Override
    public void fellesopt$attachDirtyTracker(LongSet dirtySections) {
        this.fellesopt$dirtySections = dirtySections;
    }

    @Override
    public void fellesopt$setCowSnapshot(CowLightSectionSnapshot snapshot) {
        this.fellesopt$cowSnapshot = snapshot;
        this.fellesopt$isVisibleCow = (snapshot != null);
    }

    @Override
    public CowLightSectionSnapshot fellesopt$getCowSnapshot() {
        return this.fellesopt$cowSnapshot;
    }

    @WrapMethod(method = "setLayer")
    private void fellesopt$onSetLayer(long sectionPos, DataLayer layer, Operation<Void> original) {
        LongSet dirty = this.fellesopt$dirtySections;
        if (dirty != null) {
            dirty.add(sectionPos);
        }
        original.call(sectionPos, layer);
    }

    @WrapMethod(method = "removeLayer")
    private DataLayer fellesopt$onRemoveLayer(long sectionPos, Operation<DataLayer> original) {
        LongSet dirty = this.fellesopt$dirtySections;
        if (dirty != null) {
            dirty.add(sectionPos);
        }
        return original.call(sectionPos);
    }

    @WrapMethod(method = "copyDataLayer")
    private DataLayer fellesopt$onCopyDataLayer(long sectionPos, Operation<DataLayer> original) {
        LongSet dirty = this.fellesopt$dirtySections;
        if (dirty != null) {
            dirty.add(sectionPos);
        }
        return original.call(sectionPos);
    }

    @WrapMethod(method = "getLayer")
    private DataLayer fellesopt$onGetLayer(long sectionPos, Operation<DataLayer> original) {
        if (this.fellesopt$isVisibleCow) {
            CowLightSectionSnapshot snap = this.fellesopt$cowSnapshot;
            if (snap != null) {
                return snap.getLayer(sectionPos);
            }
        }
        return original.call(sectionPos);
    }

    @WrapMethod(method = "hasLayer")
    private boolean fellesopt$onHasLayer(long sectionPos, Operation<Boolean> original) {
        if (this.fellesopt$isVisibleCow) {
            CowLightSectionSnapshot snap = this.fellesopt$cowSnapshot;
            if (snap != null) {
                return snap.getLayer(sectionPos) != null;
            }
        }
        return original.call(sectionPos);
    }
}
