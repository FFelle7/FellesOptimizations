package dev.felle.optimizations.mixin.server.sharedlight;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.datafixers.util.Function6;
import dev.felle.optimizations.sim.SharedChunkLight;
import dev.felle.optimizations.sim.WireCachedLightData;
import io.netty.buffer.ByteBuf;
import java.util.BitSet;
import java.util.List;
import java.util.function.Function;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.game.ClientboundLightUpdatePacketData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Adds copy-on-read invalidation tracking and a pre-encoded wire fast-path to
 * {@link ClientboundLightUpdatePacketData} (S1-Light true {@code byte[]} ownership).
 */
@Mixin(ClientboundLightUpdatePacketData.class)
public abstract class SharedChunkLightCodecMixin implements WireCachedLightData {
    @Unique
    private volatile SharedChunkLight.SealedWire fellesopt$wire;

    @Override
    public void fellesopt$attachWire(SharedChunkLight.SealedWire wire) {
        this.fellesopt$wire = wire;
    }

    @Override
    public boolean fellesopt$tryWriteWire(ByteBuf destination) {
        SharedChunkLight.SealedWire wire = this.fellesopt$wire;
        if (wire == null) return false;
        wire.writeTo(destination);
        return true;
    }

    @Inject(method = {"skyYMask", "blockYMask", "emptySkyYMask", "emptyBlockYMask", "skyUpdates", "blockUpdates"},
            at = @At("HEAD"), require = 6)
    private void fellesopt$touch(CallbackInfoReturnable<?> cir) {
        if (this.fellesopt$wire != null) this.fellesopt$wire = null;
    }

    @WrapOperation(
        method = "<clinit>",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/network/codec/StreamCodec;composite(Lnet/minecraft/network/codec/StreamCodec;Ljava/util/function/Function;Lnet/minecraft/network/codec/StreamCodec;Ljava/util/function/Function;Lnet/minecraft/network/codec/StreamCodec;Ljava/util/function/Function;Lnet/minecraft/network/codec/StreamCodec;Ljava/util/function/Function;Lnet/minecraft/network/codec/StreamCodec;Ljava/util/function/Function;Lnet/minecraft/network/codec/StreamCodec;Ljava/util/function/Function;Lcom/mojang/datafixers/util/Function6;)Lnet/minecraft/network/codec/StreamCodec;"
        )
    )
    private static StreamCodec<ByteBuf, ClientboundLightUpdatePacketData> fellesopt$wrapWireCodec(
        StreamCodec<ByteBuf, BitSet> c1, Function<ClientboundLightUpdatePacketData, BitSet> g1,
        StreamCodec<ByteBuf, BitSet> c2, Function<ClientboundLightUpdatePacketData, BitSet> g2,
        StreamCodec<ByteBuf, BitSet> c3, Function<ClientboundLightUpdatePacketData, BitSet> g3,
        StreamCodec<ByteBuf, BitSet> c4, Function<ClientboundLightUpdatePacketData, BitSet> g4,
        StreamCodec<ByteBuf, List<byte[]>> c5, Function<ClientboundLightUpdatePacketData, List<byte[]>> g5,
        StreamCodec<ByteBuf, List<byte[]>> c6, Function<ClientboundLightUpdatePacketData, List<byte[]>> g6,
        Function6<BitSet, BitSet, BitSet, BitSet, List<byte[]>, List<byte[]>, ClientboundLightUpdatePacketData> factory,
        Operation<StreamCodec<ByteBuf, ClientboundLightUpdatePacketData>> original
    ) {
        StreamCodec<ByteBuf, ClientboundLightUpdatePacketData> delegate = original.call(
            c1, g1, c2, g2, c3, g3, c4, g4, c5, g5, c6, g6, factory);
        return new StreamCodec<>() {
            @Override
            public ClientboundLightUpdatePacketData decode(ByteBuf buf) {
                return delegate.decode(buf);
            }

            @Override
            public void encode(ByteBuf buf, ClientboundLightUpdatePacketData value) {
                if ((Object) value instanceof WireCachedLightData wc && wc.fellesopt$tryWriteWire(buf)) {
                    SharedChunkLight.recordWireFastWrite();
                    return;
                }
                delegate.encode(buf, value);
            }
        };
    }
}
