package dev.felle.optimizations.servertest.mixin;

import dev.felle.optimizations.servertest.StageFingerprint;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import java.util.concurrent.CompletableFuture;
import net.minecraft.server.level.GenerationChunkHolder;
import net.minecraft.util.StaticCache2D;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatusTasks;
import net.minecraft.world.level.chunk.status.ChunkStep;
import net.minecraft.world.level.chunk.status.WorldGenContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ChunkStatusTasks.class)
public abstract class LightStageMixin {
    @WrapOperation(method="initializeLight", at=@At(value="INVOKE",
        target="Lnet/minecraft/world/level/chunk/ChunkAccess;initializeLightSources()V"))
    private static void lab$initialize(ChunkAccess chunk, Operation<Void> original) {
        StageFingerprint.sky("initializeStart",chunk);
        original.call(chunk);
        StageFingerprint.sky("initializeEnd",chunk);
    }
    @Inject(method = "light", at = @At("HEAD"))
    private static void lab$beforeLight(WorldGenContext context, ChunkStep step, StaticCache2D<GenerationChunkHolder> cache,
            ChunkAccess chunk, CallbackInfoReturnable<CompletableFuture<ChunkAccess>> cir) {
        StageFingerprint.sky("beforeLight",chunk);
        StageFingerprint.record("beforeLight", chunk);
    }
    @Inject(method = "full", at = @At("HEAD"))
    private static void lab$beforeFull(WorldGenContext context, ChunkStep step, StaticCache2D<GenerationChunkHolder> cache,
            ChunkAccess chunk, CallbackInfoReturnable<CompletableFuture<ChunkAccess>> cir) {
        StageFingerprint.sky("beforeFull",chunk);
        StageFingerprint.record("beforeFull", chunk);
    }
}
