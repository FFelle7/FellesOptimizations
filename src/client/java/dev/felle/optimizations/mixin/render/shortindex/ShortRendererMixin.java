package dev.felle.optimizations.mixin.render.shortindex;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.textures.GpuSampler;
import dev.felle.optimizations.core.ShortIndexLayout;
import dev.felle.optimizations.core.ShortIndexSupport;
import dev.felle.optimizations.render.gpu.ShortIndexScope;
import net.caffeinemc.mods.sodium.client.gpu.device.batch.MultiDrawBatch;
import net.caffeinemc.mods.sodium.client.gpu.device.context.DrawContext;
import net.caffeinemc.mods.sodium.client.gpu.device.context.GLDrawContext;
import net.caffeinemc.mods.sodium.client.render.chunk.ChunkRenderMatrices;
import net.caffeinemc.mods.sodium.client.render.chunk.SharedQuadIndexBuffer;
import net.caffeinemc.mods.sodium.client.render.chunk.lists.ChunkRenderListIterable;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.DefaultTerrainRenderPasses;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.TerrainRenderPass;
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.format.ChunkMeshFormats;
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.format.ChunkVertexType;
import net.caffeinemc.mods.sodium.client.render.viewport.CameraTransform;
import net.caffeinemc.mods.sodium.client.util.FogParameters;
import net.minecraft.client.renderer.oit.OitStage;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets="net.caffeinemc.mods.sodium.client.render.chunk.DefaultChunkRenderer",remap=false)
public abstract class ShortRendererMixin {
    @Shadow @Final private SharedQuadIndexBuffer sharedIndexBuffer;
    @Shadow @Final private DrawContext drawContext;
    @Unique private ShortIndexScope fellesopt$indices;
    // Shared only for the dynamic extent of a render-thread render() call.
    @Unique private static int fellesopt$depth;
    @Unique private static ShortIndexScope fellesopt$activeIndices;

    @Inject(method="<init>",at=@At("RETURN"),require=1)
    private void fellesopt$init(ChunkVertexType type,CallbackInfo ci) {
        if (type==ChunkMeshFormats.COMPACT && drawContext.getClass()==GLDrawContext.class &&
                getClass().getName().equals("net.caffeinemc.mods.sodium.client.render.chunk.DefaultChunkRenderer")) {
            fellesopt$indices=new ShortIndexScope();
            ShortIndexSupport.renderers++;
        } else ShortIndexSupport.rejectedRenderers++;
    }

    @WrapMethod(method="render(Lnet/caffeinemc/mods/sodium/client/render/chunk/ChunkRenderMatrices;Lnet/caffeinemc/mods/sodium/client/render/chunk/lists/ChunkRenderListIterable;Lnet/caffeinemc/mods/sodium/client/render/chunk/terrain/TerrainRenderPass;Lnet/caffeinemc/mods/sodium/client/render/viewport/CameraTransform;Lnet/caffeinemc/mods/sodium/client/util/FogParameters;ZLcom/mojang/renderpearl/api/commands/RenderPass;Lcom/mojang/renderpearl/api/textures/GpuSampler;Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;Lcom/mojang/renderpearl/api/buffers/GpuBuffer;Lnet/minecraft/client/renderer/oit/OitStage;)V")
    private void fellesopt$scope(ChunkRenderMatrices matrices,ChunkRenderListIterable list,TerrainRenderPass terrain,
            CameraTransform camera,FogParameters fog,boolean sorted,RenderPass pass,GpuSampler sampler,
            GpuBufferSlice globals,GpuBuffer times,OitStage stage,Operation<Void> original) {
        if (!RenderSystem.isOnRenderThread() || drawContext.getClass()!=GLDrawContext.class) {
            original.call(matrices,list,terrain,camera,fog,sorted,pass,sampler,globals,times,stage);
            return;
        }
        boolean outer=fellesopt$depth==0;
        RenderPass saved=outer ? null : drawContext.getPass();
        ShortIndexScope root=outer ? fellesopt$indices : fellesopt$activeIndices;
        Throwable primary=null;
        ++fellesopt$depth;
        try {
            if (outer) {
                fellesopt$activeIndices=root;
                if (root!=null && stage==null && (terrain==DefaultTerrainRenderPasses.SOLID ||
                        terrain==DefaultTerrainRenderPasses.CUTOUT)) {
                    root.begin(pass,sharedIndexBuffer.getBufferObject());
                }
            } else {
                ShortIndexSupport.nested++;
                if (root!=null) root.interrupt();
            }
            original.call(matrices,list,terrain,camera,fog,sorted,pass,sampler,globals,times,stage);
        } catch (RuntimeException | Error error) {
            primary=error;
            if (outer && root!=null) root.aborted(error);
            throw error;
        } finally {
            try {
                if (outer) {
                    if (root!=null) root.end();
                } else {
                    // Verified GLDrawContext stores only pass. endDraw() is a no-op.
                    drawContext.setContext(saved,null);
                    if (fellesopt$depth==2 && root!=null) root.afterNested();
                }
            } catch (RuntimeException | Error restore) {
                if (primary==null) throw restore;
                if (restore!=primary) primary.addSuppressed(restore);
            } finally {
                --fellesopt$depth;
                if (outer) fellesopt$activeIndices=null;
            }
        }
    }

    @Inject(method="render(Lnet/caffeinemc/mods/sodium/client/render/chunk/ChunkRenderMatrices;Lnet/caffeinemc/mods/sodium/client/render/chunk/lists/ChunkRenderListIterable;Lnet/caffeinemc/mods/sodium/client/render/chunk/terrain/TerrainRenderPass;Lnet/caffeinemc/mods/sodium/client/render/viewport/CameraTransform;Lnet/caffeinemc/mods/sodium/client/util/FogParameters;ZLcom/mojang/renderpearl/api/commands/RenderPass;Lcom/mojang/renderpearl/api/textures/GpuSampler;Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;Lcom/mojang/renderpearl/api/buffers/GpuBuffer;Lnet/minecraft/client/renderer/oit/OitStage;)V",at=@At(value="INVOKE",
            target="Lnet/caffeinemc/mods/sodium/client/gpu/device/batch/MultiDrawBatch;draw(Lnet/caffeinemc/mods/sodium/client/gpu/device/context/DrawContext;)V"),require=1)
    private void fellesopt$beforeBatch(CallbackInfo ci,@Local MultiDrawBatch batch) {
        if (fellesopt$indices==null || fellesopt$depth!=1 || fellesopt$activeIndices!=fellesopt$indices ||
                !RenderSystem.isOnRenderThread()) return;
        var layout=batch instanceof ShortIndexLayout.Source s ? s.fellesopt$indexLayout() : null;
        fellesopt$indices.before(drawContext.getPass(),layout,batch.size,batch.getMaxElementCount());
    }

    @Inject(method="render(Lnet/caffeinemc/mods/sodium/client/render/chunk/ChunkRenderMatrices;Lnet/caffeinemc/mods/sodium/client/render/chunk/lists/ChunkRenderListIterable;Lnet/caffeinemc/mods/sodium/client/render/chunk/terrain/TerrainRenderPass;Lnet/caffeinemc/mods/sodium/client/render/viewport/CameraTransform;Lnet/caffeinemc/mods/sodium/client/util/FogParameters;ZLcom/mojang/renderpearl/api/commands/RenderPass;Lcom/mojang/renderpearl/api/textures/GpuSampler;Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;Lcom/mojang/renderpearl/api/buffers/GpuBuffer;Lnet/minecraft/client/renderer/oit/OitStage;)V",at=@At(value="INVOKE",shift=At.Shift.AFTER,
            target="Lnet/caffeinemc/mods/sodium/client/gpu/device/batch/MultiDrawBatch;draw(Lnet/caffeinemc/mods/sodium/client/gpu/device/context/DrawContext;)V"),require=1)
    private void fellesopt$afterBatch(CallbackInfo ci) {
        if (fellesopt$indices!=null && fellesopt$depth==1 && fellesopt$activeIndices==fellesopt$indices &&
                RenderSystem.isOnRenderThread()) fellesopt$indices.submitted();
    }

    @Inject(method="delete()V",at=@At("HEAD"),require=1)
    private void fellesopt$release(CallbackInfo ci) {
        if (fellesopt$indices!=null) {
            fellesopt$indices.close();
            fellesopt$indices=null;
        }
    }
}
