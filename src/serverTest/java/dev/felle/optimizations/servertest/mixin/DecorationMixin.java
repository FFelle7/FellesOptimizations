package dev.felle.optimizations.servertest.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.felle.optimizations.servertest.DecorationTrace;
import dev.felle.optimizations.servertest.StageFingerprint;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.placement.FeaturePlacer;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.ChunkPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ChunkGenerator.class)
public abstract class DecorationMixin {
    @WrapMethod(method = "applyBiomeDecoration")
    private void lab$scope(WorldGenLevel level, ChunkAccess chunk, StructureManager manager, Operation<Void> original) {
        try (var scope = DecorationTrace.start(level, chunk)) {
            if (scope != null) StageFingerprint.record("beforeDecoration", chunk);
            original.call(level, chunk, manager);
            if (scope != null) StageFingerprint.record("afterDecoration", chunk);
        }
    }

    @WrapOperation(method = "applyBiomeDecoration", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/level/levelgen/WorldgenRandom;setFeatureSeed(JII)V"), require = 2)
    private void lab$seed(WorldgenRandom rng, long base, int index, int step, Operation<Void> original) {
        original.call(rng, base, index, step);
        DecorationTrace.seed(rng, base, index, step);
    }

    @WrapOperation(method = "applyBiomeDecoration", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/level/levelgen/placement/FeaturePlacer;placeWithBiomeCheck(Lnet/minecraft/world/level/levelgen/placement/PlacedFeature;Lnet/minecraft/util/RandomSource;Lnet/minecraft/core/BlockPos;)Z"))
    private boolean lab$name(FeaturePlacer placer, PlacedFeature feature, RandomSource rng, BlockPos pos, Operation<Boolean> original) {
        DecorationTrace.feature(feature);
        return original.call(placer, feature, rng, pos);
    }

    @Inject(method = "lambda$applyBiomeDecoration$3", at = @At("HEAD"))
    private void lab$structure(WorldGenLevel level, StructureManager manager, WorldgenRandom rng, ChunkAccess chunk,
            ChunkPos pos, StructureStart start, CallbackInfo ci) {
        DecorationTrace.structure(start);
    }
}
