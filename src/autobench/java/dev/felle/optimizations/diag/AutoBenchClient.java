package dev.felle.optimizations.diag;

import dev.felle.optimizations.core.Boot;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.loader.api.FabricLoader;

/** Separate local test entry point, absent from the universal mod. */
public final class AutoBenchClient implements ClientModInitializer {
    @Override public void onInitializeClient() {
        if (!Boot.safeMode()) AutoBenchRunner.installIfRequested(FabricLoader.getInstance().getConfigDir());
    }
}
