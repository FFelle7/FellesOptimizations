package dev.felle.optimizations.diag;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.context.CommandContext;
import dev.felle.optimizations.core.Boot;
import dev.felle.optimizations.core.Feature;
import dev.felle.optimizations.core.Features;
import dev.felle.optimizations.core.Setting;
import dev.felle.optimizations.sim.Pregen;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.client.Minecraft;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.Component;

/** Client-only diagnostics, fixed-camera benchmarks, gameplay recordings, feature toggles, settings and tools. */
public final class FellesOptCommand {
    private FellesOptCommand() {}

    public static void register(CommandDispatcher<FabricClientCommandSource> dispatcher) {
        dispatcher.register(ClientCommands.literal("fellesopt")
            .executes(ctx -> send(ctx, StatsReport.lines()))
            .then(ClientCommands.literal("health").executes(ctx -> send(ctx, OptimizationHealth.export())))
            .then(ClientCommands.literal("stats").executes(ctx -> send(ctx, StatsReport.lines())))
            .then(ClientCommands.literal("trace")
                .then(ClientCommands.literal("chunks")
                    .executes(ctx -> send(ctx, ClientChunkTrace.report()))
                    .then(ClientCommands.literal("start").executes(ctx -> {
                        ClientChunkTrace.start();
                        return send(ctx, ClientChunkTrace.report());
                    }))
                    .then(ClientCommands.literal("stop").executes(ctx -> {
                        ClientChunkTrace.stop();
                        return send(ctx, ClientChunkTrace.report());
                    }))))
            .then(ClientCommands.literal("stutter").executes(ctx -> send(ctx, StatsReport.stutterLines())))
            .then(ClientCommands.literal("record")
                .executes(ctx -> GameplayRecorder.start(GameplayRecorder.DEFAULT_SECONDS, chat()) ? 1 : 0)
                .then(ClientCommands.argument("seconds", IntegerArgumentType.integer(GameplayRecorder.MIN_SECONDS, GameplayRecorder.MAX_SECONDS))
                    .executes(ctx -> GameplayRecorder.start(IntegerArgumentType.getInteger(ctx, "seconds"), chat()) ? 1 : 0))
                .then(ClientCommands.literal("status").executes(ctx -> { GameplayRecorder.status(chat()); return 1; }))
                .then(ClientCommands.literal("stop").executes(ctx -> {
                    if (!GameplayRecorder.stop()) chat().accept("No gameplay recording is running.");
                    return 1;
                }))
                .then(ClientCommands.literal("cancel").executes(ctx -> { GameplayRecorder.cancel(chat()); return 1; })))
            .then(ClientCommands.literal("jvm").executes(ctx -> {
                List<String> advice = JvmAdvisor.advise(JvmAdvisor.current());
                return send(ctx, advice.isEmpty() ? List.of("JVM settings look fine.") : advice);
            }))
            .then(ClientCommands.literal("bench")
                .executes(ctx -> Bench.start(chat()) ? 1 : 0)
                .then(ClientCommands.literal("cancel").executes(ctx -> {
                    Bench.cancel("cancelled by command");
                    return 1;
                }))
                .then(ClientCommands.literal("all").executes(ctx -> {
                    List<Feature> all = new ArrayList<>();
                    for (Feature f : Features.ALL) if (Bench.benchable(f)) all.add(f);
                    return Bench.start(chat(), all) ? 1 : 0;
                }))
                .then(ClientCommands.argument("feature", StringArgumentType.word())
                    .suggests((ctx, b) -> SharedSuggestionProvider.suggest(Features.ALL.stream().filter(Bench::benchable).map(f -> f.id), b))
                    .executes(ctx -> {
                        Feature f = Features.byId(StringArgumentType.getString(ctx, "feature"));
                        if (f == null) {
                            ctx.getSource().sendError(Component.literal("Unknown feature."));
                            return 0;
                        }
                        return Bench.start(chat(), List.of(f)) ? 1 : 0;
                    })))
            .then(ClientCommands.literal("toggle")
                .then(ClientCommands.argument("feature", StringArgumentType.word())
                    .suggests((ctx, b) -> SharedSuggestionProvider.suggest(Features.ALL.stream().filter(f -> !f.internal).map(f -> f.id), b))
                    .then(ClientCommands.literal("on").executes(ctx -> toggle(ctx, true)))
                    .then(ClientCommands.literal("off").executes(ctx -> toggle(ctx, false)))))
            .then(ClientCommands.literal("settings").executes(ctx -> {
                List<String> lines = new ArrayList<>();
                for (Setting s : Setting.ALL) lines.add(s.description + " Now " + s.get() + " (" + s.min + "-" + s.max + ", default " + s.defaultValue + ").");
                return send(ctx, lines);
            }))
            .then(ClientCommands.literal("set")
                .then(ClientCommands.argument("setting", StringArgumentType.word())
                    .suggests((ctx, b) -> SharedSuggestionProvider.suggest(Setting.ALL.stream().map(s -> s.key), b))
                    .then(ClientCommands.argument("value", IntegerArgumentType.integer())
                        .executes(ctx -> {
                            Setting s = Setting.byKey(StringArgumentType.getString(ctx, "setting"));
                            if (s == null) {
                                ctx.getSource().sendError(Component.literal("Unknown setting. See /fellesopt settings."));
                                return 0;
                            }
                            if (!Boot.tryPersistSetting(s, IntegerArgumentType.getInteger(ctx, "value"))) {
                                ctx.getSource().sendError(Component.literal(Boot.settingsProblem()));
                                return 0;
                            }
                            ctx.getSource().sendFeedback(Component.literal(s.key + " is now " + s.get()));
                            return 1;
                        }))))
            .then(ClientCommands.literal("optimize").executes(ctx -> send(ctx, PerformancePreset.apply())))
            .then(ClientCommands.literal("preset")
                .executes(ctx -> send(ctx, PerformancePreset.show()))
                .then(ClientCommands.literal("apply").executes(ctx -> send(ctx, PerformancePreset.apply()))
                    .then(ClientCommands.literal("near-identical").executes(ctx ->
                        send(ctx, PerformancePreset.apply(PerformancePreset.Profile.NEAR_IDENTICAL))))
                    .then(ClientCommands.literal("competitive").executes(ctx ->
                        send(ctx, PerformancePreset.apply(PerformancePreset.Profile.COMPETITIVE))))
                    .then(ClientCommands.literal("emergency").executes(ctx ->
                        send(ctx, PerformancePreset.apply(PerformancePreset.Profile.EMERGENCY))))
                    .then(ClientCommands.literal("low").executes(ctx ->
                        send(ctx, PerformancePreset.applyTier(dev.felle.optimizations.core.GraphicsTier.LOW))))
                    .then(ClientCommands.literal("medium").executes(ctx ->
                        send(ctx, PerformancePreset.applyTier(dev.felle.optimizations.core.GraphicsTier.MEDIUM))))
                    .then(ClientCommands.literal("high").executes(ctx ->
                        send(ctx, PerformancePreset.applyTier(dev.felle.optimizations.core.GraphicsTier.HIGH))))
                    .then(ClientCommands.literal("ultra").executes(ctx ->
                        send(ctx, PerformancePreset.applyTier(dev.felle.optimizations.core.GraphicsTier.ULTRA)))))
                .then(ClientCommands.literal("undo-migration").executes(ctx -> undoMigration(ctx, false))
                    .then(ClientCommands.literal("confirm-legacy").executes(ctx -> undoMigration(ctx, true))))
                .then(ClientCommands.literal("undo").executes(ctx -> send(ctx, PerformancePreset.undo()))))
            .then(ClientCommands.literal("pregen")
                .then(ClientCommands.literal("stop").executes(ctx -> { var server = Minecraft.getInstance().getSingleplayerServer(); if (server == null) return 0; Pregen.stop(server, chat()); return 1; }))
                .then(ClientCommands.literal("status").executes(ctx -> send(ctx, List.of(Pregen.status(Minecraft.getInstance().getSingleplayerServer())))))
                .then(ClientCommands.argument("radius", IntegerArgumentType.integer(1, 128)).executes(ctx -> {
                    Minecraft mc = Minecraft.getInstance();
                    var server = mc.getSingleplayerServer();
                    if (server == null || mc.player == null) {
                        ctx.getSource().sendError(Component.literal("Pre-generation only works in singleplayer."));
                        return 0;
                    }
                    var chunk = mc.player.chunkPosition();
                    var dimension = mc.player.level().dimension();
                    return Pregen.start(server, dimension, chunk.x(), chunk.z(), IntegerArgumentType.getInteger(ctx, "radius"), chat()) ? 1 : 0;
                }))));
    }

    private static int undoMigration(CommandContext<FabricClientCommandSource> ctx, boolean confirmLegacy) {
        if (Bench.running() || GameplayRecorder.busy()) return send(ctx, List.of("Finish measuring before restoring settings."));
        try {
            boolean legacy = Boot.hasUnboundBackup();
            if (legacy && !confirmLegacy) {
                return send(ctx, List.of("This older backup has no fingerprint. Inspect fellesoptimizations-before-lossless.json first.",
                    "To restore only the Felles options from that file, use /fellesopt preset undo-migration confirm-legacy."));
            }
            if (Boot.restoreBeforeLossless(confirmLegacy)) {
                if (!legacy) PerformancePreset.restoreLegacyOptionSnapshot();
                return send(ctx, List.of("Pre-migration settings saved. Restart to apply the Felles options."));
            }
            return send(ctx, List.of("No matching migration backup is available. Check for manual edits or safe mode."));
        } catch (Exception error) {
            ctx.getSource().sendError(Component.literal("Could not restore pre-migration settings: " + error.getMessage()));
            return 0;
        }
    }

    private static int toggle(CommandContext<FabricClientCommandSource> ctx, boolean on) {
        String id = StringArgumentType.getString(ctx, "feature");
        Feature f = Features.byId(id);
        if (f == null) {
            ctx.getSource().sendError(Component.literal("Unknown feature: " + id));
            return 0;
        }
        if (!Boot.tryPersist(f, on)) {
            ctx.getSource().sendError(Component.literal(Boot.settingsProblem()));
            return 0;
        }
        f.setRuntimeEnabled(on);
        ctx.getSource().sendFeedback(Component.literal(f.id + " saved " + (on ? "on" : "off")
            + ". Current status is " + f.status() + (!f.runtimeSwitchable && f.configEnabled() != on ? ". Restart to apply." : "")));
        return 1;
    }

    private static int send(CommandContext<FabricClientCommandSource> ctx, List<String> lines) {
        for (String line : lines) ctx.getSource().sendFeedback(Component.literal(line));
        return 1;
    }

    /** Chat output usable after the command returned and from other threads (it hops to the render thread). */
    private static Consumer<String> chat() {
        Minecraft mc = Minecraft.getInstance();
        var connection = mc.getConnection();
        return text -> {
            mc.execute(() -> {
                if (mc.player != null && mc.getConnection() == connection) mc.player.sendSystemMessage(Component.literal("[FellesOpt] " + text));
            });
        };
    }
}
