package dev.felle.optimizations.mixin.server.worldgen;

import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.felle.optimizations.sim.worldgen.FastCountablePaletteData;
import dev.felle.optimizations.sim.worldgen.FastPaletteCount;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(LevelChunkSection.class)
public abstract class FastPaletteCountMixin {
    @SuppressWarnings("unchecked")
    @WrapOperation(method = "recalcBlockCounts", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/level/chunk/PalettedContainer;count(Lnet/minecraft/world/level/chunk/PalettedContainer$CountConsumer;)V"))
    private <T> void fellesopt$sectionCount(PalettedContainer<T> states,
            PalettedContainer.CountConsumer<T> consumer, Operation<Void> original) {
        if (dev.felle.optimizations.sim.worldgen.WorldgenOptimizations.isRuntimeEnabled()
                && states.getClass() == PalettedContainer.class
                && consumer.getClass().getName().equals("net.minecraft.world.level.chunk.LevelChunkSection$1BlockCounter")
                && consumer.getClass().getClassLoader() == LevelChunkSection.class.getClassLoader()) {
            Object data = FastPaletteCount.readData(states);
            if (data instanceof FastCountablePaletteData<?> countable
                    && ((FastCountablePaletteData<T>) countable).fellesopt$tryFastCount(consumer)) return;
        }
        original.call(states, consumer);
    }
}
