package dev.felle.optimizations.servertest.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.felle.optimizations.servertest.WireCensus;
import dev.felle.optimizations.servertest.WireView;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import java.util.zip.Deflater;
import net.minecraft.network.CompressionEncoder;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

@Mixin(CompressionEncoder.class)
abstract class WireCompressionMixin {
    @Shadow @Final private Deflater deflater;
    @Shadow @Final private byte[] encodeBuf;
    @Shadow private int threshold;

    @WrapMethod(method="encode(Lio/netty/channel/ChannelHandlerContext;Lio/netty/buffer/ByteBuf;Lio/netty/buffer/ByteBuf;)V")
    private void lab$deflate(ChannelHandlerContext context, ByteBuf input, ByteBuf out, Operation<Void> original) {
        boolean owned = context.channel().eventLoop().inEventLoop();
        int n=input.readableBytes(), offset=out.writerIndex();
        long cpu=WireCensus.cpu(), allocated=WireCensus.allocated(), t=System.nanoTime();
        boolean view=WireCensus.VIEW && owned && ((Object)this).getClass()==CompressionEncoder.class
            && WireView.tryEncode(input,out,threshold,deflater,encodeBuf);
        if (!view) original.call(context,input,out);
        (view ? WireCensus.DIRECT : n>=threshold ? WireCensus.DEFLATE : WireCensus.SMALL)
            .add(t,cpu,allocated,n,out.writerIndex()-offset,owned);
    }
}
