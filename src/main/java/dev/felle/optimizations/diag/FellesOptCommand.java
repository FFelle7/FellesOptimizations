package dev.felle.optimizations.diag;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.context.CommandContext;
import dev.felle.optimizations.core.Boot;
import dev.felle.optimizations.core.Feature;
import dev.felle.optimizations.core.Features;
import java.util.List;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.client.Minecraft;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.Component;

/** Client-only diagnostics, fixed-camera benchmarks, gameplay recordings and feature toggles. */
public final class FellesOptCommand {
    private FellesOptCommand() {}

    public static void register(CommandDispatcher<FabricClientCommandSource> dispatcher) {
        dispatcher.register(ClientCommands.literal("fellesopt")
            .executes(ctx -> send(ctx, StatsReport.lines()))
            .then(ClientCommands.literal("stats").executes(ctx -> send(ctx, StatsReport.lines())))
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
                })))
            .then(ClientCommands.literal("toggle")
                .then(ClientCommands.argument("feature", StringArgumentType.word())
                    .suggests((ctx, b) -> SharedSuggestionProvider.suggest(Features.ALL.stream().filter(f -> !f.internal).map(f -> f.id), b))
                    .then(ClientCommands.literal("on").executes(ctx -> toggle(ctx, true)))
                    .then(ClientCommands.literal("off").executes(ctx -> toggle(ctx, false))))));
    }

    private static int toggle(CommandContext<FabricClientCommandSource> ctx, boolean on) {
        String id = StringArgumentType.getString(ctx, "feature");
        Feature f = Features.byId(id);
        if (f == null) {
            ctx.getSource().sendError(Component.literal("Unknown feature: " + id));
            return 0;
        }
        Boot.persist(f, on);
        if (f.setRuntimeEnabled(on)) {
            ctx.getSource().sendFeedback(Component.literal(f.id + " is now " + (on ? "on" : "off") + " (" + f.status() + ")"));
        } else {
            ctx.getSource().sendFeedback(Component.literal(f.id + " saved as " + (on ? "on" : "off") + "; takes effect after a restart (" + f.status() + ")"));
        }
        return 1;
    }

    private static int send(CommandContext<FabricClientCommandSource> ctx, List<String> lines) {
        for (String line : lines) ctx.getSource().sendFeedback(Component.literal(line));
        return 1;
    }

    /** Chat output usable after the command returned (the benchmark reports later). */
    private static Consumer<String> chat() {
        return text -> {
            Minecraft mc = Minecraft.getInstance();
            if (mc.player != null) mc.player.sendSystemMessage(Component.literal("[FellesOpt] " + text));
        };
    }
}
