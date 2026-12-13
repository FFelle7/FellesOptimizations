package dev.felle.optimizations.mixin.server.autosave;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalIntRef;
import dev.felle.optimizations.sim.DeferredAutosave;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import java.util.function.BooleanSupplier;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Util;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ImposterProtoChunk;
import net.minecraft.world.level.chunk.LevelChunk;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Spreads the periodic autosave of {@link ChunkMap#saveAllChunks(boolean)} over later ticks.
 *
 * <p>At high render distances (RD=32 = 4,225 loaded chunks) the periodic autosave serializes every dirty chunk inside
 * one server tick. Here it writes an immediate batch and queues the rest in {@link DeferredAutosave}, which drains a
 * guaranteed minimum every tick (more while there is spare time).
 *
 * <p>Everything else is vanilla: flushing saves, shutdown, {@code /save-all}, the autosave an empty server takes before
 * pausing, and {@code /save-off}, during which nothing queued is written.
 */
@Mixin(ChunkMap.class)
public abstract class SmoothAutosaveMixin {
    @Shadow private volatile Long2ObjectLinkedOpenHashMap<ChunkHolder> visibleChunkMap;
    @Shadow @Final private ServerLevel level;

    @Shadow
    private boolean saveChunkIfNeeded(ChunkHolder holder, long now) {
        throw new AssertionError();
    }

    @Unique private static final int IMMEDIATE_AUTOSAVE_BUDGET = 24;
    @Unique private static final Logger FELLESOPT_LOG = LoggerFactory.getLogger("FellesOptimizations/autosave");
    /** Evidence in the log that the feature ran, once each per session rather than every five minutes. */
    @Unique private static boolean fellesopt$reportedDeferral;
    @Unique private static boolean fellesopt$reportedDrain;

    @Unique private final DeferredAutosave fellesopt$deferred = new DeferredAutosave();

    // This call occurs only in the non-flushing branch. Leave vanilla's iteration, cooldown reset, flush
    // synchronization and other wrappers intact. A new periodic pass never resets the old queue's position.
    @WrapOperation(method = "saveAllChunks", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/server/level/ChunkMap;saveChunkIfNeeded(Lnet/minecraft/server/level/ChunkHolder;J)Z"))
    private boolean fellesopt$smoothAutosave(ChunkMap map, ChunkHolder holder, long now, Operation<Boolean> original,
                                              @Share("savedNow") LocalIntRef savedNow) {
        if (!DeferredAutosave.periodicRunning()) return original.call(map, holder, now);
        if (savedNow.get() >= IMMEDIATE_AUTOSAVE_BUDGET
                && holder.wasAccessibleSinceLastSave() && holder.isReadyForSaving()) {
            ChunkAccess chunk = holder.getLatestChunk();
            if ((chunk instanceof LevelChunk || chunk instanceof ImposterProtoChunk) && chunk.isUnsaved()
                    && fellesopt$deferred.defer(holder.getPos().pack())) return false;
        }
        boolean saved = original.call(map, holder, now);
        if (saved) savedNow.set(savedNow.get() + 1);
        return saved;
    }

    @Inject(method = "saveAllChunks", at = @At("RETURN"))
    private void fellesopt$afterSave(boolean flush, CallbackInfo ci, @Share("savedNow") LocalIntRef savedNow) {
        if (flush) {
            fellesopt$deferred.clear();
        } else if (DeferredAutosave.periodicRunning() && !fellesopt$reportedDeferral && this.fellesopt$deferred.size() > 0) {
            fellesopt$reportedDeferral = true;
            FELLESOPT_LOG.info("Periodic autosave wrote {} chunks now and spread {} over the following ticks",
                savedNow.get(), this.fellesopt$deferred.size());
        }
    }

    @Inject(method = "tick(Ljava/util/function/BooleanSupplier;)V", at = @At("TAIL"))
    private void fellesopt$drainDeferred(BooleanSupplier haveTime, CallbackInfo ci) {
        if (this.fellesopt$deferred.size() == 0 || this.level.noSave()) {
            return;
        }
        long now = Util.getMillis();
        this.fellesopt$deferred.drain(new DeferredAutosave.Chunks() {
            @Override
            public boolean isDirty(long pos) {
                ChunkHolder holder = visibleChunkMap.get(pos);
                ChunkAccess chunk = holder == null ? null : holder.getLatestChunk();
                return chunk != null && chunk.isUnsaved();
            }

            @Override
            public boolean trySave(long pos) {
                return saveChunkIfNeeded(visibleChunkMap.get(pos), now);
            }
        }, haveTime);
        if (!fellesopt$reportedDrain && this.fellesopt$deferred.size() == 0) {
            fellesopt$reportedDrain = true;
            FELLESOPT_LOG.info("Deferred autosave chunks are all written");
        }
    }
}
