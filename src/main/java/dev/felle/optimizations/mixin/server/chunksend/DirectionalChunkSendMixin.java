package dev.felle.optimizations.mixin.server.chunksend;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import dev.felle.optimizations.sim.chunksend.DirectionalChunkGenFocus;
import dev.felle.optimizations.sim.chunksend.DirectionalChunkOrder;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.PlayerChunkSender;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Directional selection within the normal packet quota. Immediate chunks stay nearest-first.
 */
@Mixin(PlayerChunkSender.class)
public abstract class DirectionalChunkSendMixin {
    @Shadow @Final private LongSet pendingChunks;
    @Shadow @Final private boolean memoryConnection;
    @Shadow private float batchQuota;

    @Unique private final DirectionalChunkOrder fellesopt$recentlySent = new DirectionalChunkOrder();

    @Inject(method = "dropChunk", at = @At("TAIL"))
    private void fellesopt$onDropChunk(ServerPlayer player, ChunkPos pos, CallbackInfo ci) {
        this.fellesopt$recentlySent.remove(pos.pack());
    }

    @WrapOperation(
        method = "sendNextChunks",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/server/network/PlayerChunkSender;collectChunksToSend(Lnet/minecraft/server/level/ChunkMap;Lnet/minecraft/world/level/ChunkPos;)Ljava/util/List;"
        )
    )
    private List<LevelChunk> fellesopt$directionalCollectChunks(
        PlayerChunkSender self, ChunkMap chunkMap, ChunkPos playerPos,
        Operation<List<LevelChunk>> original, @Local(argsOnly = true) ServerPlayer player
    ) {
        int maxChunks = Mth.floor(this.batchQuota);
        int pendingCount = this.pendingChunks.size();
        if (pendingCount == 0 || maxChunks <= 0) {
            return List.of();
        }
        int px = playerPos.x();
        int pz = playerPos.z();
        float yawRad = player.getYRot() * (float) (Math.PI / 180.0);
        if (!Float.isFinite(yawRad) || chunkMap != player.level().getChunkSource().chunkMap) {
            return original.call(self, chunkMap, playerPos);
        }
        var motion = player.getKnownMovement();
        var viewer = DirectionalChunkGenFocus.Viewer.fromLookAndMotion(
            px, pz, -Mth.sin(yawRad), Mth.cos(yawRad), motion.x, motion.z);
        float fx = viewer.fx();
        float fz = viewer.fz();
        fellesopt$recentlySent.begin(chunkMap);
        List<LevelChunk> selected;
        if (this.memoryConnection || pendingCount <= maxChunks) {
            long[] bestKeys = new long[pendingCount];
            float[] bestScores = new float[pendingCount];
            int count = 0;
            LongIterator it = this.pendingChunks.iterator();
            while (it.hasNext()) {
                long key = it.nextLong();
                bestKeys[count] = key;
                bestScores[count++] = fellesopt$recentlySent.score(key, px, pz, fx, fz, Float.POSITIVE_INFINITY);
            }
            fellesopt$sortByScore(bestKeys, bestScores, count);
            selected = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                LevelChunk chunk = chunkMap.getChunkToSend(bestKeys[i]);
                if (chunk != null) selected.add(chunk);
            }
        } else {
            selected = fellesopt$recentlySent.selectReady(this.pendingChunks, maxChunks, px, pz, fx, fz,
                chunkMap::getChunkToSend);
        }

        for (LevelChunk chunk : selected) {
            long key = chunk.getPos().pack();
            this.pendingChunks.remove(key);
            fellesopt$recentlySent.add(key);
        }
        return selected;
    }

    @Unique
    private static void fellesopt$sortByScore(long[] keys, float[] scores, int n) {
        // Quicksort on primitive parallel arrays (zero boxing).
        fellesopt$qsort(keys, scores, 0, n - 1);
    }

    @Unique
    private static void fellesopt$qsort(long[] keys, float[] scores, int lo, int hi) {
        if (hi - lo < 16) {
            for (int i = lo + 1; i <= hi; i++) {
                float sv = scores[i];
                long kv = keys[i];
                int j = i - 1;
                while (j >= lo && scores[j] > sv) {
                    scores[j + 1] = scores[j];
                    keys[j + 1] = keys[j];
                    j--;
                }
                scores[j + 1] = sv;
                keys[j + 1] = kv;
            }
            return;
        }
        float pivot = scores[(lo + hi) >>> 1];
        int i = lo, j = hi;
        while (i <= j) {
            while (scores[i] < pivot) i++;
            while (scores[j] > pivot) j--;
            if (i <= j) {
                float ts = scores[i]; scores[i] = scores[j]; scores[j] = ts;
                long tk = keys[i]; keys[i] = keys[j]; keys[j] = tk;
                i++; j--;
            }
        }
        if (lo < j) fellesopt$qsort(keys, scores, lo, j);
        if (i < hi) fellesopt$qsort(keys, scores, i, hi);
    }
}
