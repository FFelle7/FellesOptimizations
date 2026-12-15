package dev.felle.optimizations.mixin.server.cowlight;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.felle.optimizations.sim.CowDataLayerStorageMap;
import dev.felle.optimizations.sim.CowLightSectionSnapshot;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.lighting.DataLayerStorageMap;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

/**
 * Tracks section mutations on {@code updatingSectionData} and serves wait-free COW snapshot reads on
 * {@code visibleSectionData}.
 *
 * <p>Uses {@code @WrapMethod} on hot read paths ({@code getLayer}, {@code hasLayer}) instead of cancellable
 * {@code @Inject} to eliminate {@code CallbackInfoReturnable} allocation. Reads acquire the single volatile
 * {@code fellesopt$cowSnapshot} reference directly (no out-of-order non-volatile guard flag).
 */
@Mixin(DataLayerStorageMap.class)
public abstract class DataLayerStorageMapCowMixin implements CowDataLayerStorageMap {
    @Shadow @Final @Mutable protected Long2ObjectOpenHashMap<DataLayer> map;

    @Unique
    private LongSet fellesopt$dirtySections;

    @Unique
    private volatile CowLightSectionSnapshot fellesopt$cowSnapshot;

    @Override
    public boolean fellesopt$canStartEmpty() {
        return this.map != null && this.map.getClass() == Long2ObjectOpenHashMap.class
            && this.map.isEmpty() && this.map.defaultReturnValue() == null
            && this.fellesopt$dirtySections == null && this.fellesopt$cowSnapshot == null;
    }

    @Override
    public void fellesopt$attachDirtyTracker(LongSet dirtySections) {
        this.fellesopt$dirtySections = dirtySections;
    }

    @Override
    public void fellesopt$installReadOnlyProxy() {
        this.map = new CowLightSectionSnapshot.ReadOnlyLayerMap(this);
    }

    @Override
    public void fellesopt$setCowSnapshot(CowLightSectionSnapshot snapshot) {
        this.fellesopt$cowSnapshot = snapshot;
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
        CowLightSectionSnapshot snap = this.fellesopt$cowSnapshot;
        if (snap != null) {
            return snap.getLayer(sectionPos);
        }
        return original.call(sectionPos);
    }

    @WrapMethod(method = "hasLayer")
    private boolean fellesopt$onHasLayer(long sectionPos, Operation<Boolean> original) {
        CowLightSectionSnapshot snap = this.fellesopt$cowSnapshot;
        if (snap != null) {
            return snap.getLayer(sectionPos) != null;
        }
        return original.call(sectionPos);
    }
}
