package dev.felle.optimizations.mixin.render.modelcontext;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.felle.optimizations.render.TextureOpacity;
import dev.felle.optimizations.render.gpu.GpuInstancedItemRenderer;
import dev.felle.optimizations.render.gpu.GpuInstancedModelRenderer;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import net.minecraft.client.Minecraft;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.resources.ReloadInstance;
import net.minecraft.server.packs.resources.ReloadableResourceManager;
import net.minecraft.util.Unit;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(Minecraft.class)
abstract class OpacityReloadMixin {
    @WrapOperation(
        method = "reloadResourcePacks(ZLnet/minecraft/client/GameLoadCookie;)Ljava/util/concurrent/CompletableFuture;",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/server/packs/resources/ReloadableResourceManager;createReload(Ljava/util/concurrent/Executor;Ljava/util/concurrent/Executor;Ljava/util/concurrent/CompletableFuture;Ljava/util/List;)Lnet/minecraft/server/packs/resources/ReloadInstance;"))
    private ReloadInstance fellesopt$trackOpacityReload(ReloadableResourceManager manager, Executor background,
                                                       Executor owner, CompletableFuture<Unit> initial,
                                                       List<PackResources> packs, Operation<ReloadInstance> original) {
        TextureOpacity.beginReload();
        boolean items = dev.felle.optimizations.core.ExperimentalFlags.gpuInstancedItems();
        boolean models = dev.felle.optimizations.core.ExperimentalFlags.gpuInstancedModels();
        if (items) GpuInstancedItemRenderer.instance().beginReload();
        if (models) GpuInstancedModelRenderer.instance().beginReload();
        ReloadInstance reload = original.call(manager, background, owner, initial, packs);
        TextureOpacity.trackReloadCompletion(reload.done());
        reload.done().whenComplete((ignored, error) -> Minecraft.getInstance().execute(() -> {
            if (items) GpuInstancedItemRenderer.instance().endReload();
            if (models) GpuInstancedModelRenderer.instance().endReload();
        }));
        return reload;
    }
}
