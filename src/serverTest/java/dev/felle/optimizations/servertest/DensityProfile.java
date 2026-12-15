package dev.felle.optimizations.servertest;

import dev.felle.optimizations.sim.worldgen.WorldgenOptimizations;
import java.lang.management.ManagementFactory;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.commands.Commands;

/** Development-only process-wide counters. Sampling at command boundaries leaves the hot loop alone. */
public final class DensityProfile implements ModInitializer {
    private Snapshot from;

    @Override public void onInitialize() {
        if (!Boolean.getBoolean("fellesopt.densityProfile")) return;
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> from = null);
        CommandRegistrationCallback.EVENT.register((dispatcher, context, environment) ->
            dispatcher.register(Commands.literal("densityprofile")
                .requires(Commands.<net.minecraft.commands.CommandSourceStack>hasPermission(Commands.LEVEL_ADMINS)
                    .and(source -> source.getEntity() == null))
                .then(Commands.literal("start").executes(ctx -> {
                    if (from != null) return 0;
                    Snapshot.capture(); // initialize management counters before timing
                    System.out.println("DENSITY_PROFILE_START enabled=" + DensityProgram.ENABLED + " " + DensityProgram.summary());
                    from = Snapshot.capture();
                    return 1;
                }))
                .then(Commands.literal("stop").executes(ctx -> {
                    if (from == null) return 0;
                    Snapshot to = Snapshot.capture();
                    System.out.println("DENSITY_PROFILE_STOP " + to.delta(from));
                    from = null;
                    return 1;
                }))));
    }

    private record Snapshot(long nanos, long cpu, long bytes, long heap, long loaded, long unloaded,
                            long calls, long values, long passes, long merged, long fills, long ore,
                            long auditedCalls, long auditedValues, long auditFailures) {
        static Snapshot capture() {
            long cpu = ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean os
                ? os.getProcessCpuTime() : -1;
            long allocated = ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean threads
                && threads.isThreadAllocatedMemorySupported() && threads.isThreadAllocatedMemoryEnabled()
                ? threads.getTotalThreadAllocatedBytes() : -1;
            var classes = ManagementFactory.getClassLoadingMXBean();
            return new Snapshot(System.nanoTime(), cpu, allocated, ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed(),
                classes.getTotalLoadedClassCount(), classes.getUnloadedClassCount(), DensityProgram.CALLS.sum(),
                DensityProgram.VALUES.sum(), DensityProgram.PASSES_SAVED.sum(), DensityProgram.MERGED.sum(),
                WorldgenOptimizations.DO_FILL_CHUNKS.sum(), WorldgenOptimizations.ORE_VEINS_ACTIVE.sum(),
                DensityProgram.AUDIT_CALLS.sum(), DensityProgram.AUDIT_VALUES.sum(), DensityProgram.AUDIT_FAILURES.sum());
        }

        private static long difference(long a, long b) { return b < 0 || a < b ? -1 : a - b; }

        String delta(Snapshot start) {
            return "enabled=" + DensityProgram.ENABLED + " wallNs=" + (nanos - start.nanos)
                + " processCpuNs=" + difference(cpu, start.cpu) + " allocatedBytes=" + difference(bytes, start.bytes)
                + " usedHeapBefore=" + start.heap + " usedHeapAfter=" + heap
                + " classesLoaded=" + (loaded - start.loaded) + " classesUnloaded=" + (unloaded - start.unloaded)
                + " calls=" + (calls - start.calls) + " values=" + (values - start.values)
                + " passesAvoided=" + (passes - start.passes) + " mergedCalls=" + (merged - start.merged)
                + " fillChunks=" + (fills - start.fills) + " oreActive=" + (ore - start.ore)
                + " audit=" + DensityProgram.AUDIT + " auditCalls=" + (auditedCalls - start.auditedCalls)
                + " auditValues=" + (auditedValues - start.auditedValues) + " auditFailures=" + (auditFailures - start.auditFailures)
                + " " + DensityProgram.compilationSummary();
        }
    }
}
