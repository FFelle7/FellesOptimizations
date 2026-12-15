package dev.felle.optimizations.mixin.server.worldgen;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.felle.optimizations.sim.worldgen.FastUniformSection;
import dev.felle.optimizations.sim.worldgen.WorldgenOptimizations;
import java.util.Arrays;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Zero-allocation, section-cached, uniform-short-circuiting, column-cached, heightmap-eliding fast {@code BlockColumn}
 * for {@code MaterialSystem.buildSurface} (WG-6 / WG-6B / WG-20A).
 *
 * <p>Uses non-capturing {@code @WrapOperation} on {@code ChunkAccess.getBlockState} / {@code setBlockState}. Caches
 * {@code LevelChunkSection[]}, the active section, its single-value uniform {@link BlockState} (O(1) bypass of
 * {@code PalettedContainer.get} for uniform air/stone/deepslate sections), and a per-column read cache that eliminates
 * duplicate {@code PalettedContainer.get} lookups between the {@code stoneDepthBelow} lookahead loop and the outer
 * downward scan.
 */
@Mixin(targets = "net.minecraft.world.level.levelgen.material.MaterialSystem$1")
public abstract class FastMaterialColumnMixin {
    @Shadow @Final private ChunkAccess val$protoChunk;
    @Shadow @Final private int val$minY;
    @Shadow @Final private int val$maxY;

    @Unique private LevelChunkSection[] fellesopt$sections;
    @Unique private int fellesopt$minSecY;
    @Unique private int fellesopt$cachedSecY = Integer.MIN_VALUE;
    @Unique private LevelChunkSection fellesopt$cachedSec;
    @Unique private BlockState fellesopt$cachedUniform;
    @Unique private boolean fellesopt$fastProto;
    @Unique private boolean fellesopt$initialized;
    @Unique private int fellesopt$lastReadX = Integer.MIN_VALUE;
    @Unique private int fellesopt$lastReadY = Integer.MIN_VALUE;
    @Unique private int fellesopt$lastReadZ = Integer.MIN_VALUE;
    @Unique private BlockState fellesopt$lastReadState;
    @Unique private BlockState[] fellesopt$colCache;
    @Unique private int fellesopt$colX = Integer.MIN_VALUE;
    @Unique private int fellesopt$colZ = Integer.MIN_VALUE;
    @Unique private int fellesopt$colMinIdx = Integer.MAX_VALUE;
    @Unique private int fellesopt$colMaxIdx = -1;

    @Unique
    private void fellesopt$init() {
        fellesopt$initialized = true;
        fellesopt$sections = this.val$protoChunk.getSections();
        fellesopt$minSecY = this.val$protoChunk.getMinSectionY();
        fellesopt$fastProto = this.val$protoChunk instanceof ProtoChunk pc
            && !pc.getPersistedStatus().isOrAfter(ChunkStatus.INITIALIZE_LIGHT);
        int h = this.val$maxY - this.val$minY + 1;
        if (h > 0 && h <= 4096) {
            fellesopt$colCache = new BlockState[h];
        }
    }

    @Unique
    private LevelChunkSection fellesopt$sectionFor(int y) {
        int sy = y >> 4;
        if (sy != fellesopt$cachedSecY) {
            fellesopt$cachedSecY = sy;
            LevelChunkSection sec = fellesopt$sections[sy - fellesopt$minSecY];
            fellesopt$cachedSec = sec;
            if (sec.hasOnlyAir()) {
                fellesopt$cachedUniform = Blocks.AIR.defaultBlockState();
            } else if (sec instanceof FastUniformSection fus) {
                fellesopt$cachedUniform = fus.fellesopt$getUniformBlockState();
            } else {
                fellesopt$cachedUniform = null;
            }
        }
        return fellesopt$cachedSec;
    }

    @Unique
    private void fellesopt$invalidateOnWrite(int x, int y, int z) {
        fellesopt$lastReadY = Integer.MIN_VALUE;
        if ((y >> 4) == fellesopt$cachedSecY) {
            fellesopt$cachedUniform = null;
        }
        if (fellesopt$colCache != null && x == fellesopt$colX && z == fellesopt$colZ) {
            int idx = y - this.val$minY;
            if (idx >= fellesopt$colMinIdx && idx <= fellesopt$colMaxIdx) {
                fellesopt$colCache[idx] = null;
            }
        }
    }

    @WrapOperation(
        method = "getBlock",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/world/level/chunk/ChunkAccess;getBlockState(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;"
        )
    )
    private BlockState fellesopt$fastGetBlock(ChunkAccess chunk, BlockPos pos, Operation<BlockState> original) {
        if (!WorldgenOptimizations.isRuntimeEnabled()) {
            return original.call(chunk, pos);
        }
        int y = pos.getY();
        // Outside the world a proto chunk answers void air; every column of a world that starts at height 0 reads there.
        // Inside the world but outside the generation range, an upgraded chunk can still hold its old terrain.
        if (y < this.val$minY || y > this.val$maxY) {
            return chunk.getClass() == ProtoChunk.class && chunk.isOutsideBuildHeight(y)
                ? Blocks.VOID_AIR.defaultBlockState() : original.call(chunk, pos);
        }
        if (!fellesopt$initialized) fellesopt$init();
        int x = pos.getX();
        int z = pos.getZ();
        LevelChunkSection sec = fellesopt$sectionFor(y);
        BlockState uniform = fellesopt$cachedUniform;
        if (uniform != null) {
            fellesopt$lastReadX = x;
            fellesopt$lastReadY = y;
            fellesopt$lastReadZ = z;
            fellesopt$lastReadState = uniform;
            return uniform;
        }
        BlockState[] col = fellesopt$colCache;
        if (col != null) {
            if (x != fellesopt$colX || z != fellesopt$colZ) {
                if (fellesopt$colMinIdx <= fellesopt$colMaxIdx) {
                    Arrays.fill(col, fellesopt$colMinIdx, fellesopt$colMaxIdx + 1, null);
                }
                fellesopt$colX = x;
                fellesopt$colZ = z;
                fellesopt$colMinIdx = Integer.MAX_VALUE;
                fellesopt$colMaxIdx = -1;
            }
            int idx = y - this.val$minY;
            BlockState cached = col[idx];
            if (cached != null) {
                fellesopt$lastReadX = x;
                fellesopt$lastReadY = y;
                fellesopt$lastReadZ = z;
                fellesopt$lastReadState = cached;
                return cached;
            }
            BlockState res = sec.getBlockState(x & 15, y & 15, z & 15);
            col[idx] = res;
            if (idx < fellesopt$colMinIdx) fellesopt$colMinIdx = idx;
            if (idx > fellesopt$colMaxIdx) fellesopt$colMaxIdx = idx;
            fellesopt$lastReadX = x;
            fellesopt$lastReadY = y;
            fellesopt$lastReadZ = z;
            fellesopt$lastReadState = res;
            return res;
        }
        BlockState res = sec.getBlockState(x & 15, y & 15, z & 15);
        fellesopt$lastReadX = x;
        fellesopt$lastReadY = y;
        fellesopt$lastReadZ = z;
        fellesopt$lastReadState = res;
        return res;
    }

    @WrapOperation(
        method = "setBlock",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/world/level/chunk/ChunkAccess;setBlockState(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;)Lnet/minecraft/world/level/block/state/BlockState;"
        )
    )
    private BlockState fellesopt$fastSetBlock(
        ChunkAccess chunk, BlockPos pos, BlockState state, Operation<BlockState> original
    ) {
        if (!WorldgenOptimizations.isRuntimeEnabled()) {
            return original.call(chunk, pos, state);
        }
        if (!fellesopt$initialized) fellesopt$init();
        int x = pos.getX();
        int y = pos.getY();
        int z = pos.getZ();
        if (fellesopt$fastProto && state.isSolidRender() && state.getFluidState().isEmpty()) {
            LevelChunkSection sec = fellesopt$sectionFor(y);
            int lx = x & 15;
            int ly = y & 15;
            int lz = z & 15;
            BlockState old;
            if (y == fellesopt$lastReadY && x == fellesopt$lastReadX && z == fellesopt$lastReadZ) {
                old = fellesopt$lastReadState;
            } else if (fellesopt$cachedUniform != null) {
                old = fellesopt$cachedUniform;
            } else {
                old = sec.hasOnlyAir() ? Blocks.AIR.defaultBlockState() : sec.getBlockState(lx, ly, lz);
            }
            if (old == state) {
                return old;
            }
            if (old.isSolidRender()) {
                fellesopt$invalidateOnWrite(x, y, z);
                return sec.setBlockState(lx, ly, lz, state, false);
            }
        }
        fellesopt$invalidateOnWrite(x, y, z);
        return original.call(chunk, pos, state);
    }
}
