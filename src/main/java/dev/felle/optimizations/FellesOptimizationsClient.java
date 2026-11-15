package dev.felle.optimizations;

import net.fabricmc.api.ClientModInitializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class FellesOptimizationsClient implements ClientModInitializer {
    public static final String MOD_ID = "fellesoptimizations";
    public static final Logger LOG = LoggerFactory.getLogger("FellesOptimizations");

    @Override
    public void onInitializeClient() {
        LOG.info("FellesOptimizations loaded");
    }
}
