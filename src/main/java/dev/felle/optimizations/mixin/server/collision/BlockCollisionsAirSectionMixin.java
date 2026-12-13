package dev.felle.optimizations.mixin.server.collision;

import com.google.common.collect.AbstractIterator;
import dev.felle.optimizations.sim.EmptySectionCollision;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.BlockCollisions;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.CollisionGetter;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.EntityCollisionContext;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Opt-in lazy single-chunk canonical-air section shortcut for server {@link BlockCollisions} (S4/E1).
 *
 * <p>Runs lazily on the first {@link #computeNext()} call so world mutations between construction and iteration are
 * observed identically to vanilla. Short-circuits only when the exact {@link ServerLevel} (non-debug), exact
 * {@link EntityCollisionContext}, finite padded cursor bounds inside a single chunk and 1–2 in-height sections, and
 * exact {@link LevelChunk} prove that every queried section has {@code hasOnlyAir() == true} (canonical
 * {@code Blocks.AIR}, whose collision shape is unconditionally empty).
 */
@Mixin(BlockCollisions.class)
abstract class BlockCollisionsAirSectionMixin<T> extends AbstractIterator<T> {
    @Shadow @Final private AABB box;
    @Shadow @Final private CollisionContext context;
    @Shadow @Final private CollisionGetter collisionGetter;

    @Shadow
    protected abstract BlockGetter getChunk(int x, int z);

    @Unique
    private boolean fellesopt$checkedAirFastPath;

    @Inject(method = "computeNext", at = @At("HEAD"), cancellable = true)
    private void fellesopt$skipEmptyAirSection(CallbackInfoReturnable<T> cir) {
        if (this.fellesopt$checkedAirFastPath) return;
        this.fellesopt$checkedAirFastPath = true;

        if (!EmptySectionCollision.runtimeEnabled()) return;
        if (this.collisionGetter == null || this.collisionGetter.getClass() != ServerLevel.class) {
            return;
        }
        ServerLevel level = (ServerLevel) this.collisionGetter;
        if (!level.getServer().isSameThread()) return;
        if (level.isDebug()) {
            EmptySectionCollision.recordIneligible();
            return;
        }
        if (this.context == null
            || (this.context != CollisionContext.empty() && this.context.getClass() != EntityCollisionContext.class)) {
            EmptySectionCollision.recordIneligible();
            return;
        }
        if (this.context instanceof EntityCollisionContext e && (e.isPlacement() || e.alwaysCollideWithFluid())) {
            EmptySectionCollision.recordIneligible();
            return;
        }
        AABB b = this.box;
        if (b == null
            || !Double.isFinite(b.minX) || !Double.isFinite(b.maxX)
            || !Double.isFinite(b.minY) || !Double.isFinite(b.maxY)
            || !Double.isFinite(b.minZ) || !Double.isFinite(b.maxZ)
            || b.minX < -30_000_000 || b.maxX > 30_000_000 || b.minZ < -30_000_000 || b.maxZ > 30_000_000
            || b.minY < level.getMinY() || b.maxY > level.getMaxY()) {
            EmptySectionCollision.recordIneligible();
            return;
        }

        int minX = Mth.floor(b.minX - 1.0E-7) - 1;
        int maxX = Mth.floor(b.maxX + 1.0E-7) + 1;
        int minY = Mth.floor(b.minY - 1.0E-7) - 1;
        int maxY = Mth.floor(b.maxY + 1.0E-7) + 1;
        int minZ = Mth.floor(b.minZ - 1.0E-7) - 1;
        int maxZ = Mth.floor(b.maxZ + 1.0E-7) + 1;

        int minCx = SectionPos.blockToSectionCoord(minX);
        int maxCx = SectionPos.blockToSectionCoord(maxX);
        int minCz = SectionPos.blockToSectionCoord(minZ);
        int maxCz = SectionPos.blockToSectionCoord(maxZ);
        if (minCx != maxCx || minCz != maxCz) {
            EmptySectionCollision.recordIneligible();
            return;
        }

        int minSy = SectionPos.blockToSectionCoord(minY);
        int maxSy = SectionPos.blockToSectionCoord(maxY);
        int minSecIdx = level.getSectionIndexFromSectionY(minSy);
        int maxSecIdx = level.getSectionIndexFromSectionY(maxSy);
        int sectionCount = level.getSectionsCount();
        if (minSecIdx < 0 || maxSecIdx < minSecIdx || maxSecIdx >= sectionCount || maxSecIdx - minSecIdx > 1) {
            EmptySectionCollision.recordIneligible();
            return;
        }

        BlockGetter chunk = this.getChunk(minX, minZ);
        if (chunk == null || chunk.getClass() != LevelChunk.class) {
            EmptySectionCollision.recordIneligible();
            return;
        }
        LevelChunkSection[] sections = ((LevelChunk) chunk).getSections();
        if (sections.length != sectionCount) {
            EmptySectionCollision.recordIneligible();
            return;
        }
        for (int idx = minSecIdx; idx <= maxSecIdx; idx++) {
            LevelChunkSection sec = sections[idx];
            if (sec == null || sec.getClass() != LevelChunkSection.class || !sec.hasOnlyAir()) {
                EmptySectionCollision.recordNonAir();
                return;
            }
        }
        EmptySectionCollision.recordShortCircuit();
        cir.setReturnValue(this.endOfData());
    }
}
