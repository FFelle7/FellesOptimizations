package dev.felle.optimizations.diag;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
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

/** {@code /fellesopt stats | bench [cancel] | stutter | jvm | toggle <feature> <on|off>}. Client-side only. */
public final class FellesOptCommand {
    private FellesOptCommand() {}

    public static void register(CommandDispatcher<FabricClientCommandSource> dispatcher) {
        dispatcher.register(ClientCommands.literal("fellesopt")
            .executes(ctx -> send(ctx, StatsReport.lines()))
            .then(ClientCommands.literal("stats").executes(ctx -> send(ctx, StatsReport.lines())))
            .then(ClientCommands.literal("stutter").executes(ctx -> send(ctx, StatsReport.stutterLines())))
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
