package dev.felle.optimizations.mixin.render.planes;

import dev.felle.optimizations.core.TerrainPlanes;
import dev.felle.optimizations.core.TerrainSupport;
import net.caffeinemc.mods.sodium.client.render.chunk.data.BuiltSectionMeshParts;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.DefaultTerrainRenderPasses;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.TerrainRenderPass;
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.format.ChunkMeshFormats;
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.format.ChunkVertexType;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Experimental. Scratch belongs to the individual worker build context, never a global thread-local. */
@Pseudo
@Mixin(targets="net.caffeinemc.mods.sodium.client.render.chunk.compile.ChunkBuildBuffers",remap=false)
public abstract class TerrainPlaneMixin {
    @Shadow @Final private ChunkVertexType vertexType;
    @Unique private TerrainPlanes fellesopt$planes;

    @Inject(method="createMesh(Lnet/caffeinemc/mods/sodium/client/render/chunk/terrain/TerrainRenderPass;IZZ)Lnet/caffeinemc/mods/sodium/client/render/chunk/data/BuiltSectionMeshParts;",
        at=@At("RETURN"), require=1)
    private void fellesopt$sort(TerrainRenderPass pass, int mask, boolean a, boolean b, CallbackInfoReturnable<BuiltSectionMeshParts> info) {
        var mesh=info.getReturnValue();
        if (mesh==null || (pass!=DefaultTerrainRenderPasses.SOLID && pass!=DefaultTerrainRenderPasses.CUTOUT)) return;
        if (vertexType!=ChunkMeshFormats.COMPACT || mesh.getClass()!=BuiltSectionMeshParts.class) {
            TerrainSupport.fallback.increment();
            return;
        }
        if (fellesopt$planes==null) fellesopt$planes=new TerrainPlanes();
        var data=mesh.getVertexData().getDirectBuffer();
        int n=fellesopt$planes.order(data,mesh.getVertexSegments());
        if (n<0) { TerrainSupport.fallback.increment(); return; }
        TerrainSupport.meshes.increment();
        TerrainSupport.quads.add(data.limit()/80);
        if (n!=0) (pass==DefaultTerrainRenderPasses.SOLID ? TerrainSupport.solid : TerrainSupport.cutout).add(n);
    }
}
