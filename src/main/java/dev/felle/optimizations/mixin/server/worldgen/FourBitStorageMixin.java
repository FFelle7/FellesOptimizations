package dev.felle.optimizations.mixin.server.worldgen;

import dev.felle.optimizations.sim.worldgen.FourBitStorage;
import net.minecraft.util.SimpleBitStorage;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/** A public array accessor would let callers evade S1 alias tracking. Copy only. */
@Mixin(SimpleBitStorage.class)
abstract class FourBitStorageMixin implements FourBitStorage {
    @Shadow @Final private long[] data;

    @Override
    public boolean fellesopt$copyFourBitWords(long[] scratch) {
        SimpleBitStorage self = (SimpleBitStorage) (Object) this;
        if (self.getClass() != SimpleBitStorage.class || self.getSize() != 4096 || self.getBits() != 4
            || this.data.length != 256 || scratch.length != 256 || this.data == scratch) return false;
        System.arraycopy(this.data, 0, scratch, 0, 256);
        return true;
    }
}
