package dev.felle.optimizations.mixin.server.cowlight;

import dev.felle.optimizations.sim.CowDataLayerStorageMap;
import dev.felle.optimizations.sim.CowLightSectionSnapshot;
import dev.felle.optimizations.sim.CowLightStorageHost;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.chunk.LightChunkGetter;
import net.minecraft.world.level.lighting.DataLayerStorageMap;
import net.minecraft.world.level.lighting.LayerLightSectionStorage;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Replaces full-map {@code updatingSectionData.copy()} in {@link LayerLightSectionStorage#swapSectionMap()} with
 * incremental chunk-column structural-sharing copy-on-write publication.
 */
@Mixin(LayerLightSectionStorage.class)
public abstract class LayerLightSectionStorageCowMixin<M extends DataLayerStorageMap<M>> implements CowLightStorageHost {
    @Shadow protected volatile M visibleSectionData;
    @Shadow @Final protected M updatingSectionData;
    @Shadow @Final protected LongSet changedSections;

    @Unique
    private final LongOpenHashSet fellesopt$dirtySections = new LongOpenHashSet(64);

    @Unique
    private final LongOpenHashSet fellesopt$dirtyTopColumns = new LongOpenHashSet(32);

    @Unique
    private final CowLightSectionSnapshot.Updater fellesopt$updater = new CowLightSectionSnapshot.Updater();

    @Unique
    private volatile CowLightSectionSnapshot fellesopt$visibleSnapshot;

    @Inject(method = "<init>", at = @At("TAIL"))
    private void fellesopt$initCowLightStorage(LightLayer layer, LightChunkGetter chunkSource, M map, CallbackInfo ci) {
        int initialLowestY = Integer.MAX_VALUE;
        if (this.updatingSectionData instanceof SkyDataLayerStorageMapAccessor skyAcc) {
            initialLowestY = skyAcc.fellesopt$getCurrentLowestY();
        }
        CowLightSectionSnapshot initial = CowLightSectionSnapshot.empty(initialLowestY);
        this.fellesopt$visibleSnapshot = initial;
        ((CowDataLayerStorageMap) this.updatingSectionData).fellesopt$attachDirtyTracker(this.fellesopt$dirtySections);
        ((CowDataLayerStorageMap) this.visibleSectionData).fellesopt$setCowSnapshot(initial);
    }

    @Override
    public CowLightSectionSnapshot fellesopt$getVisibleSnapshot() {
        return this.fellesopt$visibleSnapshot;
    }

    @Override
    public void fellesopt$markDirtyTopColumn(long columnZeroNode) {
        this.fellesopt$dirtyTopColumns.add(columnZeroNode);
    }

    @Inject(method = "swapSectionMap", at = @At("HEAD"))
    private void fellesopt$publishRemovalOnlySwaps(CallbackInfo ci) {
        if (this.changedSections.isEmpty()
            && (!this.fellesopt$dirtySections.isEmpty() || !this.fellesopt$dirtyTopColumns.isEmpty())) {
            fellesopt$publishCowSnapshot();
        }
    }

    @Redirect(
        method = "swapSectionMap",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/world/level/lighting/DataLayerStorageMap;copy()Lnet/minecraft/world/level/lighting/DataLayerStorageMap;"
        )
    )
    private DataLayerStorageMap<M> fellesopt$cowCopyOnSwap(DataLayerStorageMap<M> updating) {
        fellesopt$publishCowSnapshot();
        return this.visibleSectionData;
    }

    @Unique
    private void fellesopt$publishCowSnapshot() {
        Long2IntOpenHashMap topSections = null;
        int lowestY = Integer.MAX_VALUE;
        if (this.updatingSectionData instanceof SkyDataLayerStorageMapAccessor skyAcc) {
            topSections = skyAcc.fellesopt$getTopSections();
            lowestY = skyAcc.fellesopt$getCurrentLowestY();
        }
        CowLightSectionSnapshot next = this.fellesopt$updater.apply(
            this.fellesopt$visibleSnapshot,
            this.changedSections,
            this.fellesopt$dirtySections,
            this.fellesopt$dirtyTopColumns,
            this.updatingSectionData::getLayer,
            topSections,
            lowestY
        );
        this.fellesopt$visibleSnapshot = next;
        ((CowDataLayerStorageMap) this.visibleSectionData).fellesopt$setCowSnapshot(next);
        this.fellesopt$dirtySections.clear();
        this.fellesopt$dirtyTopColumns.clear();
    }
}
