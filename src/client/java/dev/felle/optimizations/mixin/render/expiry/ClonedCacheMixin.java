package dev.felle.optimizations.mixin.render.expiry;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.felle.optimizations.core.ChunkExpirySupport;
import dev.felle.optimizations.core.OrderedExpiry;
import it.unimi.dsi.fastutil.longs.Long2ReferenceLinkedOpenHashMap;
import it.unimi.dsi.fastutil.objects.ReferenceCollection;
import java.util.function.Predicate;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.At;

/** Acquires always move to the tail and stamp the current clock. Invalidate preserves order. */
@Pseudo
@Mixin(targets="net.caffeinemc.mods.sodium.client.world.cloned.ClonedChunkSectionCache", remap=false)
public abstract class ClonedCacheMixin {
    @Shadow @Final private Long2ReferenceLinkedOpenHashMap<?> positionToEntry;
    @Shadow private long time;
    @Unique private long fellesopt$previous;
    @Unique private boolean fellesopt$unordered;

    @WrapOperation(method="cleanup()V", at=@At(value="INVOKE",
        target="Lit/unimi/dsi/fastutil/objects/ReferenceCollection;removeIf(Ljava/util/function/Predicate;)Z"), require=1)
    private boolean fellesopt$drain(ReferenceCollection<Object> values, Predicate<Object> predicate, Operation<Boolean> original) {
        if (time < fellesopt$previous || !OrderedExpiry.safe(time)) fellesopt$unordered = true;
        fellesopt$previous = time;
        if (fellesopt$unordered || positionToEntry.getClass() != Long2ReferenceLinkedOpenHashMap.class
                || values != positionToEntry.values()) {
            ChunkExpirySupport.fallbacks++;
            return original.call(values, predicate);
        }
        int n = OrderedExpiry.drain(values, predicate);
        ChunkExpirySupport.passes++;
        ChunkExpirySupport.removed += n;
        ChunkExpirySupport.avoided += Math.max(0, values.size() - 1);
        return n > 0;
    }
}
