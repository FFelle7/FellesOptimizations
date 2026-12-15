package dev.felle.optimizations.mixin.server.cowlight;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.felle.optimizations.core.MixinGate;
import dev.felle.optimizations.sim.CowDataLayerStorageMap;
import dev.felle.optimizations.sim.CowLightSectionSnapshot;
import dev.felle.optimizations.sim.CowLightStorageHost;
import dev.felle.optimizations.sim.RevisionedLightStorage;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LightChunkGetter;
import net.minecraft.world.level.lighting.DataLayerStorageMap;
import net.minecraft.world.level.lighting.LayerLightSectionStorage;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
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
    private volatile CowDataLayerStorageMap fellesopt$publishedMap;

    @Unique
    private boolean fellesopt$isSkyStorage;

    @Inject(method = "<init>", at = @At("TAIL"))
    private void fellesopt$initCowLightStorage(LightLayer layer, LightChunkGetter chunkSource, M map, CallbackInfo ci) {
        // Keep the original map and publication path unless this owner can serve every visible read.
        M visible = this.visibleSectionData;
        if (map != this.updatingSectionData || map == visible
            || !(map instanceof CowDataLayerStorageMap updatingCow)
            || !(visible instanceof CowDataLayerStorageMap visibleCow)
            || map.getClass() != visible.getClass()
            || !updatingCow.fellesopt$canStartEmpty() || !visibleCow.fellesopt$canStartEmpty()
            || (layer != LightLayer.BLOCK && layer != LightLayer.SKY)
            || !CowLightStorageHost.supports(layer == LightLayer.SKY, getClass().getName(), map.getClass().getName(),
                    MixinGate.decisions())) return;
        int initialLowestY = Integer.MAX_VALUE;
        SkyDataLayerStorageMapAccessor visibleSky = null;
        if (layer == LightLayer.SKY) {
            if (!(map instanceof SkyDataLayerStorageMapAccessor skyAcc)
                || !(visible instanceof SkyDataLayerStorageMapAccessor vSky)) return;
            initialLowestY = skyAcc.fellesopt$getCurrentLowestY();
            if (initialLowestY != vSky.fellesopt$getCurrentLowestY()
                || !fellesopt$emptySky(skyAcc.fellesopt$getTopSections(), initialLowestY)
                || !fellesopt$emptySky(vSky.fellesopt$getTopSections(), initialLowestY)) return;
            visibleSky = vSky;
            this.fellesopt$isSkyStorage = true;
        }
        CowLightSectionSnapshot initial = CowLightSectionSnapshot.empty(initialLowestY);
        updatingCow.fellesopt$attachDirtyTracker(this.fellesopt$dirtySections);
        visibleCow.fellesopt$setCowSnapshot(initial);
        visibleCow.fellesopt$installReadOnlyProxy();
        if (visibleSky != null) {
            visibleSky.fellesopt$setTopSections(new CowLightSectionSnapshot.ReadOnlyTopSectionsMap(visibleCow));
        }
        this.fellesopt$publishedMap = visibleCow;
    }

    @Unique
    private static boolean fellesopt$emptySky(Long2IntOpenHashMap tops, int lowestY) {
        return tops != null && tops.getClass() == Long2IntOpenHashMap.class
            && tops.isEmpty() && tops.defaultReturnValue() == lowestY;
    }

    @Override
    public CowLightSectionSnapshot fellesopt$getVisibleSnapshot() {
        // Both sky brightness and section reads acquire the same volatile publication.
        CowDataLayerStorageMap published = this.fellesopt$publishedMap;
        return published != null && published == this.visibleSectionData ? published.fellesopt$getCowSnapshot() : null;
    }

    @Override
    public void fellesopt$markDirtyTopColumn(long columnZeroNode) {
        if (this.fellesopt$isSkyStorage) this.fellesopt$dirtyTopColumns.add(columnZeroNode);
    }

    /**
     * Prevents the vanilla retained-data aliasing quirk: when a section is removed while
     * {@code columnsToRetainQueuedDataFor} is active, vanilla moves the removed {@code DataLayer} straight from
     * {@code updatingSectionData} into {@code queuedSections} without copying. If that section is then re-added
     * and written before the next {@code swapSectionMap()}, {@code changedSections.add(pos)} returns false and
     * mutates the still-published layer in place. Copying before storing in {@code queuedSections} isolates the
     * published snapshot while keeping {@code queuedSections} and {@code updatingSectionData} reference-identical.
     */
    @WrapOperation(
        method = "markNewInconsistencies",
        at = @At(
            value = "INVOKE",
            target = "Lit/unimi/dsi/fastutil/longs/Long2ObjectMap;put(JLjava/lang/Object;)Ljava/lang/Object;"
        )
    )
    private Object fellesopt$copyPublishedRetainedLayer(Long2ObjectMap<DataLayer> map, long sectionPos, Object value,
                                                        Operation<Object> original) {
        CowDataLayerStorageMap published = this.fellesopt$publishedMap;
        if (published != null && value instanceof DataLayer layer) {
            CowLightSectionSnapshot snap = published.fellesopt$getCowSnapshot();
            if (snap != null && snap.getLayer(sectionPos) == layer) {
                value = layer.copy();
                CowLightSectionSnapshot.recordRetainedCopy();
            }
        }
        return original.call(map, sectionPos, value);
    }

    @Inject(method = "swapSectionMap", at = @At("HEAD"))
    private void fellesopt$publishRemovalOnlySwaps(CallbackInfo ci) {
        if (this.fellesopt$publishedMap == null) return;
        if (this.fellesopt$publishedMap != this.visibleSectionData) {
            // A replacement visible map belongs to its provider. Retire our tracker permanently.
            ((CowDataLayerStorageMap) this.updatingSectionData).fellesopt$attachDirtyTracker(null);
            this.fellesopt$publishedMap = null;
            this.fellesopt$isSkyStorage = false;
            fellesopt$releaseDirtySets();
            return;
        }
        if (this.changedSections.isEmpty()
            && (!this.fellesopt$dirtySections.isEmpty() || !this.fellesopt$dirtyTopColumns.isEmpty())) {
            RevisionedLightStorage rev = (Object) this instanceof RevisionedLightStorage r ? r : null;
            LongOpenHashSet bumpedSections = rev != null && !this.fellesopt$dirtySections.isEmpty()
                ? new LongOpenHashSet(this.fellesopt$dirtySections) : null;
            LongOpenHashSet bumpedColumns = rev != null && !this.fellesopt$dirtyTopColumns.isEmpty()
                ? new LongOpenHashSet(this.fellesopt$dirtyTopColumns) : null;
            if (rev != null) rev.fellesopt$bumpDirtyStripes(bumpedSections, bumpedColumns);
            try {
                fellesopt$publishCowSnapshot();
            } finally {
                if (rev != null) rev.fellesopt$bumpDirtyStripes(bumpedSections, bumpedColumns);
            }
        }
    }

    @WrapOperation(
        method = "swapSectionMap",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/world/level/lighting/DataLayerStorageMap;copy()Lnet/minecraft/world/level/lighting/DataLayerStorageMap;"
        )
    )
    private DataLayerStorageMap<M> fellesopt$cowCopyOnSwap(DataLayerStorageMap<M> updating,
                                                         Operation<DataLayerStorageMap<M>> original) {
        if (this.fellesopt$publishedMap == null || updating != this.updatingSectionData
            || this.fellesopt$publishedMap != this.visibleSectionData) return original.call(updating);
        fellesopt$publishCowSnapshot();
        return this.visibleSectionData;
    }

    @Unique
    private void fellesopt$publishCowSnapshot() {
        Long2IntOpenHashMap topSections = null;
        int lowestY = Integer.MAX_VALUE;
        if (this.fellesopt$isSkyStorage && this.updatingSectionData instanceof SkyDataLayerStorageMapAccessor skyAcc) {
            topSections = skyAcc.fellesopt$getTopSections();
            lowestY = skyAcc.fellesopt$getCurrentLowestY();
        }
        CowLightSectionSnapshot next = this.fellesopt$updater.apply(
            this.fellesopt$publishedMap.fellesopt$getCowSnapshot(),
            this.changedSections,
            this.fellesopt$dirtySections,
            this.fellesopt$dirtyTopColumns,
            this.updatingSectionData::getLayer,
            topSections,
            lowestY
        );
        if (this.fellesopt$isSkyStorage && this.visibleSectionData instanceof SkyDataLayerStorageMapAccessor visibleSky
            && visibleSky.fellesopt$getCurrentLowestY() != lowestY) {
            visibleSky.fellesopt$setCurrentLowestY(lowestY);
        }
        this.fellesopt$publishedMap.fellesopt$setCowSnapshot(next);
        fellesopt$releaseDirtySets();
    }

    @Unique
    private void fellesopt$releaseDirtySets() {
        int sections = this.fellesopt$dirtySections.size();
        int columns = this.fellesopt$dirtyTopColumns.size();
        this.fellesopt$dirtySections.clear();
        this.fellesopt$dirtyTopColumns.clear();
        if (sections > 32768) this.fellesopt$dirtySections.trim(64);
        if (columns > 4096) this.fellesopt$dirtyTopColumns.trim(32);
    }
}
