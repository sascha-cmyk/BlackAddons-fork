package org.blackaddons.platform.mixin.network;

import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import net.minecraft.network.PacketEncoder;
import net.minecraft.network.protocol.Packet;
import org.blackaddons.platform.util.PacketTracer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Size of each sent packet once encoded (before compression), for {@code /blackaddons packets}. */
@Mixin(PacketEncoder.class)
public abstract class PacketEncoderTraceMixin {

    @Inject(
        method = "encode(Lio/netty/channel/ChannelHandlerContext;Lnet/minecraft/network/protocol/Packet;Lio/netty/buffer/ByteBuf;)V",
        at = @At("RETURN"),
        require = 0
    )
    private void blackaddons$traceSize(ChannelHandlerContext context, Packet<?> packet, ByteBuf output, CallbackInfo ci) {
        try {
            PacketTracer.onEncoded(packet, output.readableBytes());
        } catch (LinkageError | RuntimeException ignored) {
            // Measuring must never break sending.
        }
    }
}
