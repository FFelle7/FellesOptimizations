package dev.felle.optimizations.servertest;

import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;

public final class AquiferTrialSuite {
    // Keep timed fills out of the default batch, which has asynchronous generation tests.
    @GameTest(maxTicks = 15000, environment = "fellesoptimizations_server_test:aquifer")
    public void aquiferDistanceParity(GameTestHelper helper) throws Exception {
        if (Boolean.getBoolean("fellesopt.rankFillTrial")) {
            AquiferFillTrial.run(helper);
        } else {
            AquiferTrial.run();
        }
        helper.succeed();
    }
}
