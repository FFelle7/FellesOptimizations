package dev.felle.optimizations.mixin.render.smoothlight;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.felle.optimizations.core.WorkloadCounters;
import java.util.Deque;
import net.minecraft.client.multiplayer.ClientLevel;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/**
 * Replaces vanilla's {@code ClientLevel.pollLightUpdates()} cliff (which drains 10..99 tasks per frame below 1,000
 * queued updates and then dumps the entire queue synchronously in one frame at >= 1,000, causing 50-90 ms frame
 * hitches during fast flight at RD=32) with a smooth per-frame nanosecond time budget.
 *
 * <p>Guarantees forward progress (at least 10 tasks per frame), drains more than vanilla during fast frames (up to
 * 1.5 ms normal, 3.0 ms under heavy backlog > 500), and prevents multi-frame light-drain stalls.
 */
@Mixin(ClientLevel.class)
public abstract class ClientLevelSmoothLightMixin {
    private static final int MIN_TASKS_PER_FRAME = 10;
    private static final int HEAVY_BACKLOG_THRESHOLD = 500;
    private static final long NORMAL_BUDGET_NANOS = 1_500_000L;
    private static final long BACKLOG_BUDGET_NANOS = 3_000_000L;

    @Shadow @Final private Deque<Runnable> lightUpdateQueue;

    @WrapMethod(method = "pollLightUpdates")
    private void fellesopt$pollLightUpdatesBudgeted(Operation<Void> original) {
        int size = this.lightUpdateQueue.size();
        if (size == 0) return;
        long budget = size >= HEAVY_BACKLOG_THRESHOLD ? BACKLOG_BUDGET_NANOS : NORMAL_BUDGET_NANOS;
        long deadline = System.nanoTime() + budget;
        int ran = 0;
        while (true) {
            Runnable task = this.lightUpdateQueue.poll();
            if (task == null) break;
            task.run();
            ran++;
            if (ran >= MIN_TASKS_PER_FRAME && System.nanoTime() >= deadline) {
                break;
            }
        }
        if (WorkloadCounters.DETAIL) WorkloadCounters.LIGHT_TASKS.add(ran);
    }
}
