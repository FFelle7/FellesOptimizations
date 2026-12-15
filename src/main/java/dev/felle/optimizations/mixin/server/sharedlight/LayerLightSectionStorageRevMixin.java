package dev.felle.optimizations.mixin.server.sharedlight;

import dev.felle.optimizations.sim.RevisionedLightStorage;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.concurrent.atomic.AtomicLongArray;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.lighting.LayerLightSectionStorage;
import net.minecraft.world.level.lighting.LightEngine;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Lock-free per-column sequence-lock revision tracker for {@link LayerLightSectionStorage}.
 *
 * <p>Bumps the affected column stripes before and after every operation that changes the visible result of
 * {@code getDataLayerData(sectionPos)}: {@code queueSectionData}, {@code markNewInconsistencies}, and
 * {@code swapSectionMap}. Because light updates from neighboring chunks propagate into {@code changedSections} of every
 * affected section before {@code swapSectionMap} publishes {@code visibleSectionData}, all neighbor-induced lighting
 * updates automatically invalidate affected columns.
 */
@Mixin(LayerLightSectionStorage.class)
public abstract class LayerLightSectionStorageRevMixin implements RevisionedLightStorage {
    @Unique
    private static final int FELLESOPT_STRIPE_MASK = 4095;

    @Unique
    private final AtomicLongArray fellesopt$stripes = new AtomicLongArray(FELLESOPT_STRIPE_MASK + 1);

    @Unique
    private final IntOpenHashSet fellesopt$pendingInconsistencyStripes = new IntOpenHashSet(32);

    @Unique
    private final IntOpenHashSet fellesopt$pendingSwapStripes = new IntOpenHashSet(32);

    @Shadow @Final protected LongSet changedSections;
    @Shadow @Final protected Long2ObjectMap<DataLayer> queuedSections;
    @Shadow @Final private LongSet toRemove;
    @Shadow protected volatile boolean hasInconsistencies;

    @Unique
    private static int fellesopt$stripeForChunk(long chunkPosLong) {
        long h = chunkPosLong * 0x9E3779B97F4A7C15L;
        h ^= (h >>> 32);
        return ((int) h) & FELLESOPT_STRIPE_MASK;
    }

    @Unique
    private static int fellesopt$stripeForSection(long sectionPosLong) {
        return fellesopt$stripeForChunk(ChunkPos.pack(SectionPos.x(sectionPosLong), SectionPos.z(sectionPosLong)));
    }

    @Override
    public long fellesopt$columnRevision(long chunkPosLong) {
        return fellesopt$stripes.get(fellesopt$stripeForChunk(chunkPosLong));
    }

    @Override
    public void fellesopt$bumpDirtyStripes(LongSet sections, LongSet zeroColumns) {
        IntOpenHashSet unique = new IntOpenHashSet(16);
        if (sections != null && !sections.isEmpty()) {
            LongIterator it = sections.iterator();
            while (it.hasNext()) unique.add(fellesopt$stripeForSection(it.nextLong()));
        }
        if (zeroColumns != null && !zeroColumns.isEmpty()) {
            LongIterator it = zeroColumns.iterator();
            while (it.hasNext()) unique.add(fellesopt$stripeForSection(it.nextLong()));
        }
        var sIt = unique.iterator();
        while (sIt.hasNext()) {
            fellesopt$stripes.incrementAndGet(sIt.nextInt());
        }
    }

    @Inject(method = "queueSectionData", at = @At("HEAD"))
    private void fellesopt$beforeQueueSectionData(long sectionPos, DataLayer layer, CallbackInfo ci) {
        fellesopt$stripes.incrementAndGet(fellesopt$stripeForSection(sectionPos));
    }

    @Inject(method = "queueSectionData", at = @At("RETURN"))
    private void fellesopt$afterQueueSectionData(long sectionPos, DataLayer layer, CallbackInfo ci) {
        fellesopt$stripes.incrementAndGet(fellesopt$stripeForSection(sectionPos));
    }

    @Inject(method = "markNewInconsistencies", at = @At("HEAD"))
    private void fellesopt$beforeMarkInconsistencies(LightEngine<?, ?> engine, CallbackInfo ci) {
        fellesopt$pendingInconsistencyStripes.clear();
        if (!hasInconsistencies) return;
        LongIterator it = toRemove.iterator();
        while (it.hasNext()) {
            fellesopt$pendingInconsistencyStripes.add(fellesopt$stripeForSection(it.nextLong()));
        }
        LongIterator qIt = queuedSections.keySet().iterator();
        while (qIt.hasNext()) {
            fellesopt$pendingInconsistencyStripes.add(fellesopt$stripeForSection(qIt.nextLong()));
        }
        var sIt = fellesopt$pendingInconsistencyStripes.iterator();
        while (sIt.hasNext()) {
            fellesopt$stripes.incrementAndGet(sIt.nextInt());
        }
    }

    @Inject(method = "markNewInconsistencies", at = @At("RETURN"))
    private void fellesopt$afterMarkInconsistencies(LightEngine<?, ?> engine, CallbackInfo ci) {
        if (fellesopt$pendingInconsistencyStripes.isEmpty()) return;
        var sIt = fellesopt$pendingInconsistencyStripes.iterator();
        while (sIt.hasNext()) {
            fellesopt$stripes.incrementAndGet(sIt.nextInt());
        }
        fellesopt$pendingInconsistencyStripes.clear();
    }

    @Inject(method = "swapSectionMap", at = @At("HEAD"))
    private void fellesopt$beforeSwapSectionMap(CallbackInfo ci) {
        fellesopt$pendingSwapStripes.clear();
        if (changedSections.isEmpty()) return;
        LongIterator it = changedSections.iterator();
        while (it.hasNext()) {
            fellesopt$pendingSwapStripes.add(fellesopt$stripeForSection(it.nextLong()));
        }
        var sIt = fellesopt$pendingSwapStripes.iterator();
        while (sIt.hasNext()) {
            fellesopt$stripes.incrementAndGet(sIt.nextInt());
        }
    }

    @Inject(method = "swapSectionMap", at = @At("RETURN"))
    private void fellesopt$afterSwapSectionMap(CallbackInfo ci) {
        if (fellesopt$pendingSwapStripes.isEmpty()) return;
        var sIt = fellesopt$pendingSwapStripes.iterator();
        while (sIt.hasNext()) {
            fellesopt$stripes.incrementAndGet(sIt.nextInt());
        }
        fellesopt$pendingSwapStripes.clear();
    }
}
