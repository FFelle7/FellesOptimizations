package dev.felle.optimizations.sim.chunksend;

import dev.felle.optimizations.core.ExperimentalFlags;
import dev.felle.optimizations.mixin.server.chunksend.ChunkMapDispatchersAccessor;
import dev.felle.optimizations.mixin.server.chunksend.ChunkTaskDispatcherAccessor;
import java.util.ArrayList;
import net.minecraft.server.level.ChunkTaskDispatcher;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;

/** Snapshot all viewers of one level on its owner thread. A crowd clears both queues in constant time. */
public final class DirectionalChunkPublisher {
    private DirectionalChunkPublisher() {}

    public static void publish(ServerLevel level) {
        if (!ExperimentalFlags.directionalChunkSend()
                || !(level.getChunkSource().chunkMap instanceof ChunkMapDispatchersAccessor dispatchers)) return;
        var players = level.players();
        DirectionalChunkGenFocus focus = null;
        if (!players.isEmpty() && players.size() <= DirectionalChunkGenFocus.MAX_VIEWERS) {
            var viewers = new ArrayList<DirectionalChunkGenFocus.Viewer>(players.size());
            for (var player : players) {
                var pos = player.chunkPosition();
                float yaw = player.getYRot() * (float) (Math.PI / 180.0);
                var motion = player.getKnownMovement();
                viewers.add(DirectionalChunkGenFocus.Viewer.fromLookAndMotion(
                    pos.x(), pos.z(), -Mth.sin(yaw), Mth.cos(yaw), motion.x, motion.z));
            }
            focus = DirectionalChunkGenFocus.capture(viewers, System.nanoTime());
        }
        publish(dispatchers.fellesopt$worldgenDispatcher(), focus);
        publish(dispatchers.fellesopt$lightDispatcher(), focus);
    }

    private static void publish(ChunkTaskDispatcher dispatcher, DirectionalChunkGenFocus focus) {
        if (dispatcher instanceof ChunkTaskDispatcherAccessor accessor && accessor.fellesopt$queue() instanceof DimensionQueue queue) {
            queue.fellesopt$focus(focus);
        }
    }
}
