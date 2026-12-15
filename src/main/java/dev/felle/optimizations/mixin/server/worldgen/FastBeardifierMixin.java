package dev.felle.optimizations.mixin.server.worldgen;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.felle.optimizations.sim.worldgen.WorldgenOptimizations;
import java.util.List;
import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.world.level.levelgen.densityfunction.DensityBuffer;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.TerrainAdjustment;
import net.minecraft.world.level.levelgen.structure.pools.JigsawJunction;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

/**
 * WG-16B: Volume-level zero-allocation {@link Beardifier#sampleVolume}.
 *
 * <p>Eliminates both {@code AbstractImmutableList.iterator} (785.8 MiB in Lunar JFR) and per-voxel
 * {@code @WrapMethod} {@code Operation} lambda allocations (356.6 MiB in 2500x2500 Royale JFR) by wrapping
 * {@code sampleVolume} once per chunk instead of {@code sampleValueUnchecked} per voxel, clipping directly to
 * {@code affectedBox} and writing straight into {@code DensityBuffer}'s backing {@code float[]}.
 */
@Mixin(Beardifier.class)
public abstract class FastBeardifierMixin {
    @Shadow @Final private List<Beardifier.Rigid> pieces;
    @Shadow @Final private List<JigsawJunction> junctions;
    @Shadow @Final private BoundingBox affectedBox;

    @Shadow
    private static float getBuryContribution(float dx, float dy, float dz) {
        throw new AssertionError();
    }

    @Shadow
    private static float getBeardContribution(int dx, int dy, int dz, int yToGround) {
        throw new AssertionError();
    }

    @WrapMethod(method = "sampleVolume")
    private void fellesopt$fastSampleVolume(
        SamplerContext ctx, DensityBuffer buffer, DensityVolume volume, Operation<Void> original
    ) {
        if (!WorldgenOptimizations.isRuntimeEnabled()) {
            original.call(ctx, buffer, volume);
            return;
        }
        float[] out = ((DensityBufferAccessor) (Object) buffer).fellesopt$values();
        // A caller can use a buffer larger than the requested volume. Preserve the full logical fill.
        buffer.fill(0.0f);
        BoundingBox affected = this.affectedBox;
        if (affected == null || !volume.intersects(affected)
            || (this.pieces.isEmpty() && this.junctions.isEmpty())) return;

        // A sample represents its grid cell. The lower bound can belong to a cell whose origin lies
        // just outside the affected box. Compute inclusive indices once, then walk only that range.
        int x0 = Math.floorDiv(Math.max(0,affected.minX()-volume.minBlockX()),volume.stepBlockX());
        int y0 = Math.floorDiv(Math.max(0,affected.minY()-volume.minBlockY()),volume.stepBlockY());
        int z0 = Math.floorDiv(Math.max(0,affected.minZ()-volume.minBlockZ()),volume.stepBlockZ());
        int x1 = Math.min(volume.sizeX()-1,Math.floorDiv(affected.maxX()-volume.minBlockX(),volume.stepBlockX()));
        int y1 = Math.min(volume.sizeY()-1,Math.floorDiv(affected.maxY()-volume.minBlockY(),volume.stepBlockY()));
        int z1 = Math.min(volume.sizeZ()-1,Math.floorDiv(affected.maxZ()-volume.minBlockZ(),volume.stepBlockZ()));
        List<Beardifier.Rigid> pieceList = this.pieces;
        List<JigsawJunction> junctionList = this.junctions;
        int pieceCount = pieceList.size();
        int junctionCount = junctionList.size();

        for (int lz = z0; lz <= z1; lz++) {
            int bz = volume.blockZ(lz);
            for (int lx = x0; lx <= x1; lx++) {
                int bx = volume.blockX(lx);
                for (int ly = y0; ly <= y1; ly++) {
                    int by = volume.blockY(ly);
                    out[volume.indexUnchecked(lx, ly, lz)] = fellesopt$evalVoxel(
                        bx, by, bz, pieceList, pieceCount, junctionList, junctionCount
                    );
                }
            }
        }
    }

    @Unique
    private static float fellesopt$evalVoxel(
        int x, int y, int z,
        List<Beardifier.Rigid> pieceList, int pieceCount,
        List<JigsawJunction> junctionList, int junctionCount
    ) {
        float contribution = 0.0f;
        for (int i = 0; i < pieceCount; i++) {
            Beardifier.Rigid rigid = pieceList.get(i);
            BoundingBox box = rigid.box();
            int groundDelta = rigid.groundLevelDelta();
            int dx = Math.max(0, Math.max(box.minX() - x, x - box.maxX()));
            int dz = Math.max(0, Math.max(box.minZ() - z, z - box.maxZ()));
            int groundY = box.minY() + groundDelta;
            int yToGround = y - groundY;
            TerrainAdjustment adj = rigid.terrainAdjustment();
            int dy = switch (adj) {
                case NONE -> 0;
                case BURY, BEARD_THIN -> yToGround;
                case BEARD_BOX -> Math.max(0, Math.max(groundY - y, y - box.maxY()));
                case ENCAPSULATE -> Math.max(0, Math.max(box.minY() - y, y - box.maxY()));
            };
            contribution += switch (adj) {
                case NONE -> 0.0f;
                case BURY -> getBuryContribution((float) dx, (float) dy / 2.0f, (float) dz);
                case BEARD_THIN, BEARD_BOX -> getBeardContribution(dx, dy, dz, yToGround) * 0.8f;
                // Encapsulation scales the distance and then weights the contribution before accumulation.
                case ENCAPSULATE -> getBuryContribution((float) dx / 2.0f, (float) dy / 2.0f, (float) dz / 2.0f) * 0.8f;
            };
        }
        for (int i = 0; i < junctionCount; i++) {
            JigsawJunction j = junctionList.get(i);
            int dx = x - j.getSourceX();
            int dy = y - j.getSourceGroundY();
            int dz = z - j.getSourceZ();
            contribution += getBeardContribution(dx, dy, dz, dy) * 0.4f;
        }
        return contribution;
    }
}
