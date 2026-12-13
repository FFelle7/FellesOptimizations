package dev.felle.optimizations.mixin.server.sharedsections;

import dev.felle.optimizations.sim.TrackedBitStorage;
import net.minecraft.util.BitStorage;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.util.ZeroBitStorage;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/** Exposes raw-storage alias status from package-private {@code PalettedContainer$Data}. */
@Mixin(targets = "net.minecraft.world.level.chunk.PalettedContainer$Data")
abstract class PalettedDataAliasMixin implements TrackedBitStorage {
    @Shadow @Final private BitStorage storage;

    @Override
    public boolean fellesopt$rawExposed() {
        if (this.storage != null && this.storage.getClass() == ZeroBitStorage.class) return false;
        return this.storage == null || this.storage.getClass() != SimpleBitStorage.class
            || !(this.storage instanceof TrackedBitStorage tracked) || tracked.fellesopt$rawExposed();
    }
}
