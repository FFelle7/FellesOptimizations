package dev.felle.optimizations.sim;

import io.netty.buffer.ByteBuf;

/**
 * Mixin duck interface on {@code ClientboundLightUpdatePacketData} supporting pre-encoded immutable wire
 * fast-path serialization with automatic fallback whenever any mutable field accessor is touched.
 */
public interface WireCachedLightData {
    void fellesopt$attachWire(SharedChunkLight.SealedWire wire);

    boolean fellesopt$tryWriteWire(ByteBuf destination);
}
