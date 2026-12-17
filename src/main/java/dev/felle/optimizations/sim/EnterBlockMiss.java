package dev.felle.optimizations.sim;

import java.util.concurrent.atomic.LongAdder;
import net.minecraft.advancements.triggers.EnterBlockTrigger;
import net.minecraft.core.HolderSet;
import net.minecraft.world.level.block.state.BlockState;

/** No listener cache. A direct, state-independent mismatch cannot award a criterion.
 * The vanilla empty-sequence advancement context only looks up the level RNG, it never samples it.
 */
public final class EnterBlockMiss {
    public static final LongAdder skipped = new LongAdder(), passthrough = new LongAdder();
    private EnterBlockMiss() {}

    public static boolean proven(Iterable<?> listeners, BlockState state) {
        if (state==null || listeners==null) return false;
        boolean any=false;
        for (Object value : listeners) {
            if (!(value instanceof EnterBlockTrigger.TriggerInstance check)
                    || check.player().isPresent() || check.state().isPresent()
                    || !(check.block().orElse(null) instanceof HolderSet.Direct<?>)
                    || check.matches(state)) return false;
            any=true;
        }
        return any;
    }
}
