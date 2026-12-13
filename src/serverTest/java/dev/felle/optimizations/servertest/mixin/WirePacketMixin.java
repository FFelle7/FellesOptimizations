package dev.felle.optimizations.servertest.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.felle.optimizations.servertest.WireCensus;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import net.minecraft.network.PacketEncoder;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(PacketEncoder.class)
abstract class WirePacketMixin {
    @WrapMethod(method="encode(Lio/netty/channel/ChannelHandlerContext;Lnet/minecraft/network/protocol/Packet;Lio/netty/buffer/ByteBuf;)V")
    private void lab$packet(ChannelHandlerContext context, Packet<?> packet, ByteBuf out, Operation<Void> original) {
        var bucket = packet instanceof ClientboundLevelChunkWithLightPacket ? WireCensus.CHUNK : WireCensus.OTHER;
        int offset = out.writerIndex();
        long cpu = WireCensus.cpu(), allocated = WireCensus.allocated(), t = System.nanoTime();
        original.call(context,packet,out);
        bucket.add(t,cpu,allocated,0,out.writerIndex()-offset,context.channel().eventLoop().inEventLoop());
    }
}
