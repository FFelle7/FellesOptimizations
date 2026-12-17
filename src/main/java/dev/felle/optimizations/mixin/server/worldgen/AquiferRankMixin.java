package dev.felle.optimizations.mixin.server.worldgen;

import dev.felle.optimizations.sim.worldgen.AquiferRanks;
import dev.felle.optimizations.sim.worldgen.AquiferRankScope;
import net.minecraft.world.level.levelgen.Aquifer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/** Opt-in primitive stores for the pinned 26.3 loop. Slots 10 through 17
 * are initialized in order with no intermediate calls before the cursor store.
 * A miss leaves all nine original values untouched.
 */
@Mixin(Aquifer.NoiseBasedAquifer.class)
abstract class AquiferRankMixin implements AquiferRankScope.Access {
    @Shadow @Final private long[] aquiferLocationCache;
    @Shadow @Final private int gridSizeX;
    @Shadow @Final private int gridSizeZ;
    @Shadow @Final private int minGridX;
    @Shadow @Final private int minGridY;
    @Shadow @Final private int minGridZ;
    @Unique private AquiferRanks fellesopt$owner;

    // The pinned generator creates a private owner and calls doFill synchronously.
    // The active lifetime ends before any carver or surface lookup.
    @Override public boolean fellesopt$beginRanks(AquiferRanks owner) {
        if (owner == null || fellesopt$owner != null) return false;
        fellesopt$owner = owner;
        return true;
    }

    @Override public void fellesopt$endRanks() {
        fellesopt$ranks = null;
        fellesopt$owner = null;
    }

    @Unique private int[] fellesopt$ranks;
    @Unique private static final String METHOD = "computeSubstance(IIID)Lnet/minecraft/world/level/block/state/BlockState;";

    @ModifyVariable(method = METHOD, at = @At(value = "STORE", ordinal = 0), index = 10, require = 1, allow = 1)
    private int fellesopt$firstDistance(int d, int x, int y, int z, double density) {
        fellesopt$ranks = fellesopt$owner == null || d != Integer.MAX_VALUE ? null :
                fellesopt$owner.rank(aquiferLocationCache, gridSizeX, gridSizeZ,
                        minGridX, minGridY, minGridZ, x, y, z);
        return fellesopt$ranks == null ? d : fellesopt$ranks[0];
    }

    @ModifyVariable(method = METHOD, at = @At(value = "STORE", ordinal = 0), index = 11, require = 1, allow = 1)
    private int fellesopt$distance1(int value) {
        if (fellesopt$ranks != null && value != Integer.MAX_VALUE) throw new AssertionError("Unexpected site initializer 1");
        return fellesopt$ranks == null ? value : fellesopt$ranks[1];
    }

    @ModifyVariable(method = METHOD, at = @At(value = "STORE", ordinal = 0), index = 12, require = 1, allow = 1)
    private int fellesopt$distance2(int value) {
        if (fellesopt$ranks != null && value != Integer.MAX_VALUE) throw new AssertionError("Unexpected site initializer 2");
        return fellesopt$ranks == null ? value : fellesopt$ranks[2];
    }

    @ModifyVariable(method = METHOD, at = @At(value = "STORE", ordinal = 0), index = 13, require = 1, allow = 1)
    private int fellesopt$distance3(int value) {
        if (fellesopt$ranks != null && value != Integer.MAX_VALUE) throw new AssertionError("Unexpected site initializer 3");
        return fellesopt$ranks == null ? value : fellesopt$ranks[3];
    }

    @ModifyVariable(method = METHOD, at = @At(value = "STORE", ordinal = 0), index = 14, require = 1, allow = 1)
    private int fellesopt$site0(int value) {
        if (fellesopt$ranks != null && value != 0) throw new AssertionError("Unexpected site initializer 4");
        return fellesopt$ranks == null ? value : fellesopt$ranks[4];
    }

    @ModifyVariable(method = METHOD, at = @At(value = "STORE", ordinal = 0), index = 15, require = 1, allow = 1)
    private int fellesopt$site1(int value) {
        if (fellesopt$ranks != null && value != 0) throw new AssertionError("Unexpected site initializer 5");
        return fellesopt$ranks == null ? value : fellesopt$ranks[5];
    }

    @ModifyVariable(method = METHOD, at = @At(value = "STORE", ordinal = 0), index = 16, require = 1, allow = 1)
    private int fellesopt$site2(int value) {
        if (fellesopt$ranks != null && value != 0) throw new AssertionError("Unexpected site initializer 6");
        return fellesopt$ranks == null ? value : fellesopt$ranks[6];
    }

    @ModifyVariable(method = METHOD, at = @At(value = "STORE", ordinal = 0), index = 17, require = 1, allow = 1)
    private int fellesopt$site3(int value) {
        if (fellesopt$ranks != null && value != 0) throw new AssertionError("Unexpected site initializer 7");
        return fellesopt$ranks == null ? value : fellesopt$ranks[7];
    }

    @ModifyVariable(method = METHOD, at = @At(value = "STORE", ordinal = 0), index = 18, require = 1, allow = 1)
    private int fellesopt$cursor(int cursor) {
        if (fellesopt$ranks == null) return cursor;
        if (cursor != 0) throw new AssertionError("Unexpected outer loop initializer");
        fellesopt$ranks = null;
        return 2;
    }
}
