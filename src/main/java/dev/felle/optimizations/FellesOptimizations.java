package dev.felle.optimizations;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.context.CommandContext;
import dev.felle.optimizations.core.Boot;
import dev.felle.optimizations.diag.ServerChunkTrace;
import dev.felle.optimizations.diag.WorldgenTrace;
import dev.felle.optimizations.sim.EmptySectionCollision;
import dev.felle.optimizations.sim.Pregen;
import dev.felle.optimizations.sim.SharedChunkLight;
import dev.felle.optimizations.sim.SharedChunkSections;
import dev.felle.optimizations.sim.worldgen.ParallelWorldgenScheduler;
import java.util.Locale;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.DimensionArgument;
import net.minecraft.network.chat.Component;

public final class FellesOptimizations implements ModInitializer {
    @Override
    public void onInitialize() {
        org.slf4j.LoggerFactory.getLogger("FellesOptimizations")
            .info("Runtime provenance: {}", dev.felle.optimizations.core.BuildProvenance.summary());
        FabricLoader loader = FabricLoader.getInstance();
        if (loader.getEnvironmentType() == EnvType.SERVER) {
            Boot.init(loader.getConfigDir(), loader::isModLoaded, true);
            ServerLifecycleEvents.SERVER_STARTED.register(server -> Boot.crashGuard().reachedMenu());
        }
        if (dev.felle.optimizations.core.ExperimentalFlags.directionalChunkSend() && !loader.isModLoaded("vmp")) {
            ServerTickEvents.START_LEVEL_TICK.register(dev.felle.optimizations.sim.chunksend.DirectionalChunkPublisher::publish);
        }
        if (dev.felle.optimizations.core.AquiferRankCompatibility.permitted()) {
            dev.felle.optimizations.sim.worldgen.AquiferRankScope.install();
        }
        ServerTickEvents.END_SERVER_TICK.register(Pregen::onServerTick);
        ServerLifecycleEvents.SERVER_STARTING.register(SharedChunkSections::onServerStarting);
        ServerLifecycleEvents.SERVER_STARTING.register(SharedChunkLight::onServerStarting);
        ServerLifecycleEvents.SERVER_STOPPING.register(Pregen::onServerStopping);
        ServerLifecycleEvents.SERVER_STOPPED.register(Pregen::onServerStopped);
        ServerLifecycleEvents.SERVER_STOPPED.register(SharedChunkSections::onServerStopped);
        ServerLifecycleEvents.SERVER_STOPPED.register(SharedChunkLight::onServerStopped);
        ServerLifecycleEvents.SERVER_STOPPED.register(ServerChunkTrace::clear);
        ServerLifecycleEvents.SERVER_STOPPED.register(s -> {
            WorldgenTrace.logAndReset();
            if (ParallelWorldgenScheduler.TASKS_DISPATCHED.sum() > 0) {
                org.slf4j.LoggerFactory.getLogger("FellesOptimizations").info(ParallelWorldgenScheduler.summary());
            }
            ParallelWorldgenScheduler.clearAll();
        });
        ServerLifecycleEvents.START_DATA_PACK_RELOAD.register((server, rm) -> {
            SharedChunkSections.onDataPackReloadStart();
            SharedChunkLight.onDataPackReloadStart();
        });
        ServerChunkEvents.CHUNK_UNLOAD.register((world, chunk) -> {
            SharedChunkSections.onChunkUnload(chunk);
            SharedChunkLight.onChunkUnload(chunk);
        });
        CommandRegistrationCallback.EVENT.register((dispatcher, context, environment) -> registerCommands(dispatcher));
    }

    private static void registerCommands(CommandDispatcher<CommandSourceStack> dispatcher) {
        var pregen = Commands.literal("pregen")
            .then(Commands.literal("status").executes(ctx ->
                reply(ctx.getSource(), Pregen.status(ctx.getSource().getServer()))))
            .then(Commands.literal("stop").executes(ctx -> {
                Pregen.stop(ctx.getSource().getServer(), msg -> reply(ctx.getSource(), msg));
                return 1;
            }));
        pregen.then(Commands.argument("dimension", DimensionArgument.dimension())
            .then(Commands.argument("chunkX", IntegerArgumentType.integer(-1_875_000, 1_875_000))
                .then(Commands.argument("chunkZ", IntegerArgumentType.integer(-1_875_000, 1_875_000))
                    .then(Commands.argument("radius", IntegerArgumentType.integer(1, 128))
                        .executes(FellesOptimizations::startPregen)))));
        pregen.then(Commands.literal("rectangle")
            .then(Commands.argument("dimension", DimensionArgument.dimension())
                .then(Commands.argument("minBlockX", IntegerArgumentType.integer())
                    .then(Commands.argument("minBlockZ", IntegerArgumentType.integer())
                        .then(Commands.argument("maxBlockX", IntegerArgumentType.integer())
                            .then(Commands.argument("maxBlockZ", IntegerArgumentType.integer())
                                .executes(FellesOptimizations::startRectangle)))))));
        dispatcher.register(Commands.literal("fellesoptserver")
            .requires(Commands.hasPermission(Commands.LEVEL_ADMINS))
            .then(Commands.literal("stats").executes(ctx -> {
                var server = ctx.getSource().getServer();
                return reply(ctx.getSource(), String.format(Locale.ROOT, "Average MSPT: %.2f. %s",
                    server.getAverageTickTimeNanos() / 1e6, Pregen.status(server)));
            }))
            .then(Commands.literal("trace").executes(FellesOptimizations::reportServerTiming)
                .then(Commands.literal("chunks")
                    .executes(ctx -> reply(ctx.getSource(), ServerChunkTrace.report(ctx.getSource().getServer())))
                    .then(Commands.literal("start").executes(ctx -> {
                        ServerChunkTrace.start(ctx.getSource().getServer());
                        return reply(ctx.getSource(), ServerChunkTrace.report(ctx.getSource().getServer()));
                    }))
                    .then(Commands.literal("stop").executes(ctx -> {
                        ServerChunkTrace.stop(ctx.getSource().getServer());
                        return reply(ctx.getSource(), ServerChunkTrace.report(ctx.getSource().getServer()));
                    }))))
            .then(pregen));
    }

    private static int startPregen(CommandContext<CommandSourceStack> ctx) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        var source = ctx.getSource();
        return Pregen.start(source.getServer(), DimensionArgument.getDimension(ctx, "dimension").dimension(),
            IntegerArgumentType.getInteger(ctx, "chunkX"), IntegerArgumentType.getInteger(ctx, "chunkZ"),
            IntegerArgumentType.getInteger(ctx, "radius"), msg -> reply(source, msg)) ? 1 : 0;
    }

    private static int startRectangle(CommandContext<CommandSourceStack> ctx) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        var source = ctx.getSource();
        return Pregen.startRectangle(source.getServer(), DimensionArgument.getDimension(ctx, "dimension").dimension(),
            IntegerArgumentType.getInteger(ctx, "minBlockX"), IntegerArgumentType.getInteger(ctx, "minBlockZ"),
            IntegerArgumentType.getInteger(ctx, "maxBlockX"), IntegerArgumentType.getInteger(ctx, "maxBlockZ"),
            msg -> reply(source, msg)) ? 1 : 0;
    }

    private static int reportServerTiming(CommandContext<CommandSourceStack> ctx) {
        var source = ctx.getSource();
        long[] ticks = java.util.Arrays.stream(source.getServer().getTickTimesNanos()).filter(nanos -> nanos > 0).sorted().toArray();
        if (ticks.length == 0) return reply(source, "Server tick timings are unavailable.");
        int p95 = (int) Math.ceil(ticks.length * 0.95) - 1;
        return reply(source, String.format(Locale.ROOT,
            "%d recent server ticks. p95 %.2f ms, maximum %.2f ms. Chunk pipeline stages are unavailable on this command.",
            ticks.length, ticks[p95] / 1e6, ticks[ticks.length - 1] / 1e6));
    }

    private static int reply(CommandSourceStack source, String message) {
        source.sendSuccess(() -> Component.literal(message), false);
        return 1;
    }
}
