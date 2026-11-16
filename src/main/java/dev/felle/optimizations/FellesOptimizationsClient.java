package dev.felle.optimizations;

import dev.felle.optimizations.core.Boot;
import dev.felle.optimizations.core.Feature;
import dev.felle.optimizations.core.Features;
import dev.felle.optimizations.core.LunarEnv;
import dev.felle.optimizations.diag.FellesOptCommand;
import dev.felle.optimizations.diag.GameplayRecorder;
import dev.felle.optimizations.diag.JvmAdvisor;
import dev.felle.optimizations.diag.StatsReport;
import dev.felle.optimizations.diag.StutterMonitor;
import dev.felle.optimizations.sim.ClientTicks;
import dev.felle.optimizations.sim.Pregen;
import dev.felle.optimizations.sim.ServerGovernor;
import dev.felle.optimizations.sim.WorkerPriority;
import dev.felle.optimizations.visibility.Visibility;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class FellesOptimizationsClient implements ClientModInitializer {
    public static final String MOD_ID = "fellesoptimizations";
    public static final Logger LOG = LoggerFactory.getLogger("FellesOptimizations");

    @Override
    public void onInitializeClient() {
        // Normally the mixin gate has already booted; this covers a launch where no mixin config was read.
        FabricLoader loader = FabricLoader.getInstance();
        Boot.init(loader.getConfigDir(), loader::isModLoaded);
        LOG.info("FellesOptimizations loaded ({}, Sodium {})", LunarEnv.onLunar() ? "Lunar Client" : "Fabric",
            loader.isModLoaded("sodium") ? "present" : "absent");

        if (Features.DIAGNOSTICS.gateOpen()) StutterMonitor.install();
        GameplayRecorder.install();

        ClientChunkEvents.CHUNK_LOAD.register(Visibility::onChunkLoad);
        ClientChunkEvents.CHUNK_UNLOAD.register(Visibility::onChunkUnload);
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            GameplayRecorder.disconnected();
            Visibility.onDisconnect();
        });
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, context) -> FellesOptCommand.register(dispatcher));
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            ClientTicks.advance();
            WorkerPriority.tick();
        });
        // Singleplayer only: the integrated server runs in this JVM.
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            ServerGovernor.onServerTick(server);
            Pregen.onServerTick(server);
        });
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            ServerGovernor.onServerStopped();
            Pregen.onServerStopped();
        });

        ClientLifecycleEvents.CLIENT_STARTED.register(client -> {
            loadPendingTargets();
            if (Boot.crashGuard() != null) Boot.crashGuard().reachedMenu();
            LOG.info(StatsReport.summaryLine());
            for (String advice : JvmAdvisor.advise(JvmAdvisor.current())) LOG.info("FellesOptimizations JVM advice: {}", advice);
        });
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> {
            GameplayRecorder.shutdown();
            Visibility.service().stop();
            StutterMonitor.logSummary();
        });
    }

    /**
     * Loads the classes our features hook that the game has not loaded yet (for example {@code ClientLevel} before the
     * first world), so every mixin is applied, and checked, before the feature summary is logged.
     */
    private static void loadPendingTargets() {
        ClassLoader cl = FellesOptimizationsClient.class.getClassLoader();
        for (Feature f : Features.ALL) {
            for (String target : f.pendingTargets()) {
                try {
                    Class.forName(target, false, cl);
                } catch (Throwable t) {
                    LOG.warn("FellesOptimizations: could not load {} for {}", target, f.id, t);
                }
            }
        }
    }
}
