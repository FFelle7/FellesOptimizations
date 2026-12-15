package dev.felle.optimizations.mixin.server.sharedsections;

import dev.felle.optimizations.sim.SharedChunkSections;
import dev.felle.optimizations.sim.TrackedBitStorage;
import net.minecraft.util.SimpleBitStorage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Flags a {@link SimpleBitStorage} if its raw backing {@code long[]} is exposed outside vanilla wire serialization
 * or chunk saving, allowing {@link SharedChunkSections} to disqualify aliased sections.
 */
@Mixin(SimpleBitStorage.class)
abstract class SimpleBitStorageAliasMixin implements TrackedBitStorage {
    @Unique
    private boolean fellesopt$rawExposed;

    @Inject(method = "getRaw", at = @At("HEAD"))
    private void fellesopt$trackRawEscape(CallbackInfoReturnable<long[]> cir) {
        if (!SharedChunkSections.isInternalRawRead()) {
            this.fellesopt$rawExposed = true;
        }
    }

    @Override
    public boolean fellesopt$rawExposed() {
        return this.fellesopt$rawExposed;
    }
}
