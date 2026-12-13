package dev.felle.optimizations.render.gpu;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.IndexType;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import org.joml.Vector3fc;

/**
 * Bounded, generation-scoped cache of persistent immutable GPU-resident item meshes.
 *
 * <p>Enforces hard ceilings (1,024 templates, 3 MiB static GPU vertex/index storage) with LRU eviction of unpinned
 * entries and fenced retirement on eviction, resource reload, world transition or shutdown.
 */
public final class GpuItemMeshCache implements AutoCloseable {
    public static final int MAX_TEMPLATES = 1024;
    public static final long MAX_STATIC_GPU_BYTES = 3L * 1024L * 1024L;

    private static final Class<?> SMALL_IMMUTABLE_LIST = List.of(1).getClass();
    private static final Class<?> LARGE_IMMUTABLE_LIST = List.of(1, 2, 3).getClass();

    public static final class MeshEntry {
        public final long generation;
        public final List<BakedQuad> sourceKey;
        public final RenderType materialRenderType;
        public final RenderType glintRenderType;
        public final GpuBuffer vertexBuffer;
        public final int quadCount;
        public final int vertexCount;
        public final int indexCount;
        public final long vertexBytes;
        public final TextureAtlasSprite[] uniqueSprites;
        long lastUsedFrame;
        boolean retired;

        MeshEntry(long generation, List<BakedQuad> sourceKey, RenderType materialRenderType,
                  RenderType glintRenderType, GpuBuffer vertexBuffer, int quadCount, long vertexBytes,
                  TextureAtlasSprite[] uniqueSprites, long frame) {
            this.generation = generation;
            this.sourceKey = sourceKey;
            this.materialRenderType = materialRenderType;
            this.glintRenderType = glintRenderType;
            this.vertexBuffer = vertexBuffer;
            this.quadCount = quadCount;
            this.vertexCount = quadCount * 4;
            this.indexCount = quadCount * 6;
            this.vertexBytes = vertexBytes;
            this.uniqueSprites = uniqueSprites;
            this.lastUsedFrame = frame;
        }
    }

    public enum RejectReason {
        NONE,
        EMPTY_QUADS,
        MUTABLE_LIST,
        INVALID_MATERIAL,
        MIXED_MATERIAL,
        BLENDING_OR_SORTING,
        EMISSIVE,
        ANIMATED_SPRITE,
        NON_FINITE_POS,
        TOO_MANY_QUADS,
        OVER_BUDGET
    }

    /** Negative cache sentinel so rejected immutable lists are not rescanned every submit. */
    private static final class CacheSlot {
        final MeshEntry mesh;
        final RejectReason rejectReason;

        CacheSlot(MeshEntry mesh, RejectReason rejectReason) {
            this.mesh = mesh;
            this.rejectReason = rejectReason;
        }
    }

    private final FencedInstanceRing retirementOwner;
    // LinkedHashMap in access-order for LRU eviction, wrapped by identity keys via IdentityWrapper.
    private final LinkedHashMap<IdentityKey, CacheSlot> lru = new LinkedHashMap<>(128, 0.75f, true);
    private final IdentityHashMap<List<BakedQuad>, IdentityKey> keyPool = new IdentityHashMap<>();

    private GpuBuffer sharedIndexBuffer;
    private IndexType sharedIndexType = IndexType.SHORT;
    private int sharedIndexCapacityQuads;
    private long sharedIndexBytes;

    private long generation = 1L;
    private long staticVertexBytes;
    private long peakStaticBytes;
    private long hits;
    private long misses;
    private long evictions;
    private long uploads;

    public GpuItemMeshCache(FencedInstanceRing retirementOwner) {
        this.retirementOwner = retirementOwner;
    }

    public long generation() {
        return generation;
    }

    public GpuBuffer sharedIndexBuffer() {
        return sharedIndexBuffer;
    }

    public IndexType sharedIndexType() {
        return sharedIndexType;
    }

    public long staticGpuBytes() {
        return staticVertexBytes + sharedIndexBytes;
    }

    public long peakStaticBytes() {
        return peakStaticBytes;
    }

    public int entryCount() {
        return lru.size();
    }

    public long hits() { return hits; }
    public long misses() { return misses; }
    public long evictions() { return evictions; }
    public long uploads() { return uploads; }

    public static boolean isImmutableQuadList(List<BakedQuad> quads) {
        if (quads == null || quads.isEmpty()) return false;
        Class<?> cls = quads.getClass();
        return cls == SMALL_IMMUTABLE_LIST || cls == LARGE_IMMUTABLE_LIST;
    }

    /**
     * Resolves or builds a persistent GPU-resident mesh for an immutable quad list.
     *
     * @param requireImmutableList true for real built-in item lists; false allowed only for owned test fixtures.
     * @param mayEvict false for a lane that runs while another lane's batches are prepared but not yet drawn: it uses
     *                 free budget only, so it can never retire a mesh those batches reference.
     */
    public MeshEntry getOrBuild(List<BakedQuad> quads, boolean requireImmutableList,
                                long currentFrame, boolean mayEvict, RejectReason[] outReject) {
        if (quads == null || quads.isEmpty()) {
            if (outReject != null) outReject[0] = RejectReason.EMPTY_QUADS;
            return null;
        }
        if (requireImmutableList && !isImmutableQuadList(quads)) {
            if (outReject != null) outReject[0] = RejectReason.MUTABLE_LIST;
            return null;
        }
        IdentityKey key = keyPool.get(quads);
        if (key != null) {
            CacheSlot slot = lru.get(key);
            if (slot != null) {
                hits++;
                if (slot.mesh != null) {
                    slot.mesh.lastUsedFrame = currentFrame;
                    if (outReject != null) outReject[0] = RejectReason.NONE;
                    return slot.mesh;
                }
                if (outReject != null) outReject[0] = slot.rejectReason;
                return null;
            }
        }
        misses++;
        return buildAndInsert(quads, currentFrame, mayEvict, outReject);
    }

    private MeshEntry buildAndInsert(List<BakedQuad> quads, long currentFrame, boolean mayEvict,
                                     RejectReason[] outReject) {
        int quadCount = quads.size();
        if (quadCount > 16_383) {
            return cacheRejection(quads, RejectReason.TOO_MANY_QUADS, outReject);
        }
        RenderType singleMaterial = null;
        RenderType singleGlintMaterial = null;
        boolean uniformGlint = true;
        List<TextureAtlasSprite> spriteList = new ArrayList<>(4);
        for (int i = 0; i < quadCount; i++) {
            BakedQuad quad = quads.get(i);
            BakedQuad.MaterialInfo info = quad.materialInfo();
            RenderType rt = info.itemRenderType();
            if (rt == null || rt.pipeline() != RenderPipelines.ITEM_CUTOUT) {
                return cacheRejection(quads, RejectReason.INVALID_MATERIAL, outReject);
            }
            if (singleMaterial == null) {
                singleMaterial = rt;
            } else if (singleMaterial != rt) {
                return cacheRejection(quads, RejectReason.MIXED_MATERIAL, outReject);
            }
            if (uniformGlint) {
                RenderType grt = info.itemGlintRenderType();
                if (grt == null || grt.pipeline() != RenderPipelines.ITEM_CUTOUT_GLINT
                    || grt.hasBlending() || grt.sortOnUpload() || !grt.canConsolidateConsecutiveGeometry()) {
                    uniformGlint = false;
                    singleGlintMaterial = null;
                } else if (singleGlintMaterial == null) {
                    singleGlintMaterial = grt;
                } else if (singleGlintMaterial != grt) {
                    uniformGlint = false;
                    singleGlintMaterial = null;
                }
            }
            if (rt.hasBlending() || rt.sortOnUpload() || !rt.canConsolidateConsecutiveGeometry()) {
                return cacheRejection(quads, RejectReason.BLENDING_OR_SORTING, outReject);
            }
            if (info.lightEmission() != 0) {
                return cacheRejection(quads, RejectReason.EMISSIVE, outReject);
            }
            TextureAtlasSprite sprite = info.sprite();
            if (sprite != null && sprite.isAnimated()) {
                return cacheRejection(quads, RejectReason.ANIMATED_SPRITE, outReject);
            }
            for (int v = 0; v < 4; v++) {
                Vector3fc p = quad.position(v);
                if (!Float.isFinite(p.x()) || !Float.isFinite(p.y()) || !Float.isFinite(p.z())) {
                    return cacheRejection(quads, RejectReason.NON_FINITE_POS, outReject);
                }
            }
            if (sprite != null && !containsIdentity(spriteList, sprite)) {
                spriteList.add(sprite);
            }
        }

        long vertexBytes = (long) quadCount * 4L * InstancedItemPipeline.STATIC_VERTEX_STRIDE;
        long neededIndexBytes = quadCount > sharedIndexCapacityQuads ? computeIndexBufferBytes(quadCount) : 0L;
        if (!ensureBudget(vertexBytes + neededIndexBytes, currentFrame, mayEvict)) {
            if (outReject != null) outReject[0] = RejectReason.OVER_BUDGET;
            return null;
        }
        ensureSharedIndices(quadCount, currentFrame);

        ByteBuffer buf = ByteBuffer.allocateDirect((int) vertexBytes).order(ByteOrder.nativeOrder());
        for (int i = 0; i < quadCount; i++) {
            BakedQuad quad = quads.get(i);
            int packedNormal = SodiumGpuCompat.packedLocalNormal(quad);
            for (int v = 0; v < 4; v++) {
                Vector3fc pos = quad.position(v);
                long packedUv = quad.packedUV(v);
                buf.putFloat(pos.x());
                buf.putFloat(pos.y());
                buf.putFloat(pos.z());
                buf.putFloat(UVPair.unpackU(packedUv));
                buf.putFloat(UVPair.unpackV(packedUv));
                buf.putInt(packedNormal);
            }
        }
        buf.flip();

        GpuDevice device = RenderSystem.getDevice();
        GpuBuffer vbo = device.createBuffer(
            () -> "fellesopt-item-mesh-g" + generation + "-q" + quadCount,
            GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_COPY_DST,
            buf);
        uploads++;
        staticVertexBytes += vertexBytes;
        peakStaticBytes = Math.max(peakStaticBytes, staticGpuBytes());

        MeshEntry entry = new MeshEntry(
            generation, quads, singleMaterial, singleGlintMaterial, vbo, quadCount, vertexBytes,
            spriteList.toArray(TextureAtlasSprite[]::new), currentFrame);
        IdentityKey key = new IdentityKey(quads);
        keyPool.put(quads, key);
        lru.put(key, new CacheSlot(entry, RejectReason.NONE));
        if (outReject != null) outReject[0] = RejectReason.NONE;
        return entry;
    }

    private MeshEntry cacheRejection(List<BakedQuad> quads, RejectReason reason, RejectReason[] outReject) {
        if (lru.size() < MAX_TEMPLATES) {
            IdentityKey key = new IdentityKey(quads);
            keyPool.put(quads, key);
            lru.put(key, new CacheSlot(null, reason));
        }
        if (outReject != null) outReject[0] = reason;
        return null;
    }

    private boolean ensureBudget(long additionalBytes, long currentFrame, boolean mayEvict) {
        if (additionalBytes > MAX_STATIC_GPU_BYTES) return false;
        if (!mayEvict) {
            return lru.size() < MAX_TEMPLATES && staticGpuBytes() + additionalBytes <= MAX_STATIC_GPU_BYTES;
        }
        Iterator<java.util.Map.Entry<IdentityKey, CacheSlot>> it = lru.entrySet().iterator();
        while ((lru.size() >= MAX_TEMPLATES || staticGpuBytes() + additionalBytes > MAX_STATIC_GPU_BYTES) && it.hasNext()) {
            java.util.Map.Entry<IdentityKey, CacheSlot> oldest = it.next();
            CacheSlot slot = oldest.getValue();
            // Never evict a mesh used in the current frame (pinned).
            if (slot.mesh != null && slot.mesh.lastUsedFrame == currentFrame) {
                continue;
            }
            it.remove();
            keyPool.remove(oldest.getKey().list);
            evictions++;
            if (slot.mesh != null && !slot.mesh.retired) {
                slot.mesh.retired = true;
                staticVertexBytes -= slot.mesh.vertexBytes;
                retirementOwner.retireBuffer(slot.mesh.vertexBuffer, slot.mesh.vertexBytes, currentFrame);
            }
        }
        return lru.size() < MAX_TEMPLATES && staticGpuBytes() + additionalBytes <= MAX_STATIC_GPU_BYTES;
    }

    private static long computeIndexBufferBytes(int quadCount) {
        int targetQuads = Math.max(64, Integer.highestOneBit(quadCount - 1) << 1);
        return (long) targetQuads * 6L * 2L; // uint16 indices (max 16,383 quads = 65,532 verts < 65,536)
    }

    private void ensureSharedIndices(int quadCount, long currentFrame) {
        if (sharedIndexBuffer != null && sharedIndexCapacityQuads >= quadCount) return;
        int targetQuads = Math.max(64, Integer.highestOneBit(Math.max(1, quadCount) - 1) << 1);
        int indexCount = targetQuads * 6;
        int bytes = indexCount * 2;
        ByteBuffer idx = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder());
        // Match RenderSystem.sharedSequentialQuad exact diagonal split: (0, 1, 2, 2, 3, 0)
        for (int q = 0; q < targetQuads; q++) {
            int base = q * 4;
            idx.putShort((short) base);
            idx.putShort((short) (base + 1));
            idx.putShort((short) (base + 2));
            idx.putShort((short) (base + 2));
            idx.putShort((short) (base + 3));
            idx.putShort((short) base);
        }
        idx.flip();
        if (sharedIndexBuffer != null) {
            retirementOwner.retireBuffer(sharedIndexBuffer, sharedIndexBytes, currentFrame);
        }
        GpuDevice device = RenderSystem.getDevice();
        sharedIndexBuffer = device.createBuffer(
            () -> "fellesopt-item-quad-ibo-" + targetQuads,
            GpuBuffer.USAGE_INDEX | GpuBuffer.USAGE_COPY_DST,
            idx);
        sharedIndexType = IndexType.SHORT;
        sharedIndexCapacityQuads = targetQuads;
        sharedIndexBytes = bytes;
        peakStaticBytes = Math.max(peakStaticBytes, staticGpuBytes());
    }

    /** Immediately invalidates lookups and moves all live static meshes to fenced retirement. */
    public void invalidateGeneration(long currentFrame) {
        generation++;
        for (CacheSlot slot : lru.values()) {
            if (slot.mesh != null && !slot.mesh.retired) {
                slot.mesh.retired = true;
                staticVertexBytes -= slot.mesh.vertexBytes;
                retirementOwner.retireBuffer(slot.mesh.vertexBuffer, slot.mesh.vertexBytes, currentFrame);
            }
        }
        lru.clear();
        keyPool.clear();
        staticVertexBytes = 0L;
    }

    @Override
    public void close() {
        generation++;
        for (CacheSlot slot : lru.values()) {
            if (slot.mesh != null && !slot.mesh.retired) {
                slot.mesh.retired = true;
                if (!slot.mesh.vertexBuffer.isClosed()) slot.mesh.vertexBuffer.close();
            }
        }
        lru.clear();
        keyPool.clear();
        staticVertexBytes = 0L;
        if (sharedIndexBuffer != null) {
            if (!sharedIndexBuffer.isClosed()) sharedIndexBuffer.close();
            sharedIndexBuffer = null;
        }
        sharedIndexCapacityQuads = 0;
        sharedIndexBytes = 0L;
    }

    private static boolean containsIdentity(List<TextureAtlasSprite> list, TextureAtlasSprite sprite) {
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i) == sprite) return true;
        }
        return false;
    }

    private static final class IdentityKey {
        final List<BakedQuad> list;
        final int hash;

        IdentityKey(List<BakedQuad> list) {
            this.list = list;
            this.hash = System.identityHashCode(list);
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object other) {
            return this == other || (other instanceof IdentityKey k && k.list == this.list);
        }
    }
}
