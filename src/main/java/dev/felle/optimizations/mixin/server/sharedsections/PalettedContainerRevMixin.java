package dev.felle.optimizations.mixin.server.sharedsections;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.felle.optimizations.sim.RevisionedPalette;
import dev.felle.optimizations.sim.SharedChunkSections;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import net.minecraft.world.level.chunk.Strategy;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Tracks a monotonic mutation revision on every {@link PalettedContainer} write, resize, or network read, and guards
 * internal {@code write}/{@code pack} raw-array reads from falsely triggering alias disqualification.
 */
@Mixin(PalettedContainer.class)
abstract class PalettedContainerRevMixin<T> implements RevisionedPalette {
    @Unique
    private long fellesopt$wireRevision = 1L;

    @Inject(method = "getAndSet(ILjava/lang/Object;)Ljava/lang/Object;", at = @At("HEAD"))
    private void fellesopt$onGetAndSet(int index, T value, CallbackInfoReturnable<T> cir) {
        this.fellesopt$wireRevision++;
    }

    @Inject(method = "set(ILjava/lang/Object;)V", at = @At("HEAD"))
    private void fellesopt$onSet(int index, T value, CallbackInfo ci) {
        this.fellesopt$wireRevision++;
    }

    @Inject(method = "onResize(ILjava/lang/Object;)I", at = @At("HEAD"))
    private void fellesopt$onResize(int bits, T value, CallbackInfoReturnable<Integer> cir) {
        this.fellesopt$wireRevision++;
    }

    @WrapMethod(method = "read(Lnet/minecraft/network/FriendlyByteBuf;)V")
    private void fellesopt$onRead(FriendlyByteBuf buffer, Operation<Void> original) {
        this.fellesopt$wireRevision++;
        SharedChunkSections.enterInternalRawRead();
        try {
            original.call(buffer);
        } finally {
            SharedChunkSections.exitInternalRawRead();
        }
    }

    @WrapMethod(method = "getSerializedSize()I")
    private int fellesopt$guardGetSerializedSizeRawRead(Operation<Integer> original) {
        SharedChunkSections.enterInternalRawRead();
        try {
            return original.call();
        } finally {
            SharedChunkSections.exitInternalRawRead();
        }
    }

    @WrapMethod(method = "write(Lnet/minecraft/network/FriendlyByteBuf;)V")
    private void fellesopt$guardWriteRawRead(FriendlyByteBuf buffer, Operation<Void> original) {
        SharedChunkSections.enterInternalRawRead();
        try {
            original.call(buffer);
        } finally {
            SharedChunkSections.exitInternalRawRead();
        }
    }

    @WrapMethod(method = "pack(Lnet/minecraft/world/level/chunk/Strategy;)Lnet/minecraft/world/level/chunk/PalettedContainerRO$PackedData;")
    private PalettedContainerRO.PackedData<T> fellesopt$guardPackRawRead(Strategy<T> strategy,
                                                                         Operation<PalettedContainerRO.PackedData<T>> original) {
        SharedChunkSections.enterInternalRawRead();
        try {
            return original.call(strategy);
        } finally {
            SharedChunkSections.exitInternalRawRead();
        }
    }

    @Override
    public long fellesopt$wireRevision() {
        return this.fellesopt$wireRevision;
    }

    @Override
    public boolean fellesopt$hasExposedStorage() {
        return SharedChunkSections.isContainerStorageExposed((PalettedContainer<?>) (Object) this);
    }
}
