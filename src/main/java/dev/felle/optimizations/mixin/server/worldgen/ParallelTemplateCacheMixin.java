package dev.felle.optimizations.mixin.server.worldgen;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * A structure template's per-block lookup is filled lazily on first use. Vanilla places features from one thread; with
 * parallel FEATURES two workers can fill the same template at once, which a plain {@code HashMap} cannot survive.
 */
@Mixin(StructureTemplate.Palette.class)
abstract class ParallelTemplateCacheMixin {
    @Shadow @Final @Mutable private Map<Block, List<StructureTemplate.StructureBlockInfo>> cache;

    @Inject(method = "<init>", at = @At("TAIL"))
    private void fellesopt$concurrentCache(CallbackInfo ci) {
        this.cache = new ConcurrentHashMap<>();
    }
}
