package dev.felle.optimizations.mixin.server.cowlight;

import dev.felle.optimizations.sim.CowLightStorageHost;
import dev.felle.optimizations.sim.NoShrinkLongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import net.minecraft.world.level.chunk.LightChunkGetter;
import net.minecraft.world.level.lighting.DataLayerStorageMap;
import net.minecraft.world.level.lighting.LayerLightSectionStorage;
import net.minecraft.world.level.lighting.LightEngine;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Replaces {@link LightEngine}'s shrinking {@code decreaseQueue} and {@code increaseQueue} with bounded
 * {@link NoShrinkLongArrayFIFOQueue} instances to eliminate 2+ GiB of repeated expand/reduce allocation thrash.
 */
@Mixin(LightEngine.class)
public abstract class LightEngineQueueCowMixin<M extends DataLayerStorageMap<M>, S extends LayerLightSectionStorage<M>> {
    @Shadow @Final @Mutable private LongArrayFIFOQueue decreaseQueue;
    @Shadow @Final @Mutable private LongArrayFIFOQueue increaseQueue;

    @Inject(method = "<init>", at = @At("TAIL"))
    private void fellesopt$useNoShrinkLightQueues(LightChunkGetter chunkSource, S storage, CallbackInfo ci) {
        if (!(storage instanceof CowLightStorageHost host) || host.fellesopt$getVisibleSnapshot() == null) return;
        String owner = getClass().getName();
        if (!"net.minecraft.world.level.lighting.BlockLightEngine".equals(owner)
            && !"net.minecraft.world.level.lighting.SkyLightEngine".equals(owner)) return;
        if (this.decreaseQueue == null || this.increaseQueue == null || this.decreaseQueue == this.increaseQueue
            || this.decreaseQueue.getClass() != LongArrayFIFOQueue.class || this.increaseQueue.getClass() != LongArrayFIFOQueue.class
            || !this.decreaseQueue.isEmpty() || !this.increaseQueue.isEmpty()) return;
        this.decreaseQueue = new NoShrinkLongArrayFIFOQueue();
        this.increaseQueue = new NoShrinkLongArrayFIFOQueue();
    }
}
