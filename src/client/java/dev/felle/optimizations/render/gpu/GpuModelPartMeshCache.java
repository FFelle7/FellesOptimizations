package dev.felle.optimizations.render.gpu;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.device.GpuDevice;
import dev.felle.optimizations.mixin.render.gpumodel.ModelPartGpuAccessor;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.model.geom.ModelPart;
import org.joml.Vector3fc;

/**
 * Bounded generation-scoped static GPU vertex cache for {@link ModelPart} cuboid meshes (XG-5 / H1).
 *
 * <p>Each {@link ModelPart}'s immutable {@code List<ModelPart.Cube>} is baked once in local part space (24 B/vertex:
 * {@code LocalPos, UV0, LocalNormal}) and reused across every entity instance and frame until resource reload or world
 * disconnect. Evicted or invalidated buffers are retired via {@link FencedInstanceRing} so GPU buffers are never
 * destroyed while in flight.
 */
public final class GpuModelPartMeshCache implements AutoCloseable {
    public static final int MAX_ENTRIES = 2048;
    public static final long MAX_STATIC_GPU_BYTES = 4L * 1024L * 1024L;
    public static final int MAX_QUADS_PER_PART = 10_000;

    public static final class MeshEntry {
        final ModelPart part;
        final long generation;
        final GpuBuffer vertexBuffer;
        final int quadCount;
        final int indexCount;
        final long gpuBytes;
        long lastUsedFrame;

        MeshEntry(ModelPart part, long generation, GpuBuffer vertexBuffer, int quadCount, long gpuBytes, long frameId) {
            this.part = part;
            this.generation = generation;
            this.vertexBuffer = vertexBuffer;
            this.quadCount = quadCount;
            this.indexCount = quadCount * 6;
            this.gpuBytes = gpuBytes;
            this.lastUsedFrame = frameId;
        }
    }

    private final FencedInstanceRing retirementOwner;
    private final LinkedHashMap<IdentityKey, MeshEntry> lru = new LinkedHashMap<>(256, 0.75f, true);
    private final IdentityHashMap<ModelPart, IdentityKey> keyCache = new IdentityHashMap<>(256);

    private long generation = 1L;
    private long staticGpuBytes;
    private long peakStaticGpuBytes;
    private GpuBuffer sharedQuadIbo;
    private int sharedQuadIboQuads;

    private long hits;
    private long misses;
    private long uploads;
    private long evictions;

    private static final class IdentityKey {
        final ModelPart part;
        final int hash;

        IdentityKey(ModelPart part) {
            this.part = part;
            this.hash = System.identityHashCode(part);
        }

        @Override
        public int hashCode() { return hash; }

        @Override
        public boolean equals(Object o) {
            return o instanceof IdentityKey other && this.part == other.part;
        }
    }

    public GpuModelPartMeshCache(FencedInstanceRing retirementOwner) {
        this.retirementOwner = retirementOwner;
    }

    /**
     * @param mayEvict false for a lane that runs while another lane's batches are prepared but not yet drawn: it uses
     *                 free budget only, so it can never retire a mesh those batches reference.
     */
    public MeshEntry getOrBuild(ModelPart part, long currentFrameId, boolean mayEvict) {
        if (part == null) return null;
        IdentityKey key = keyCache.get(part);
        if (key != null) {
            MeshEntry existing = lru.get(key);
            if (existing != null && existing.generation == generation) {
                existing.lastUsedFrame = currentFrameId;
                hits++;
                return existing;
            }
        }
        misses++;
        List<ModelPart.Cube> cubes = ((ModelPartGpuAccessor) (Object) part).fellesopt$cubes();
        if (cubes == null || cubes.isEmpty()) return null;

        int quadCount = 0;
        for (int c = 0; c < cubes.size(); c++) {
            ModelPart.Cube cube = cubes.get(c);
            if (cube == null) continue;
            int sodiumQuads = SodiumGpuCompat.sodiumCuboidQuadCount(cube);
            if (sodiumQuads >= 0) {
                quadCount += sodiumQuads;
                continue;
            }
            if (cube.polygons == null) continue;
            for (int p = 0; p < cube.polygons.length; p++) {
                ModelPart.Polygon poly = cube.polygons[p];
                if (poly == null || poly.vertices() == null || poly.vertices().length != 4) return null;
                quadCount++;
            }
        }
        if (quadCount <= 0 || quadCount > MAX_QUADS_PER_PART) return null;

        long vboBytes = (long) quadCount * 4L * InstancedEntityPipeline.STATIC_ENTITY_VERTEX_STRIDE;
        if (vboBytes > MAX_STATIC_GPU_BYTES) return null;
        if (!ensureBudget(vboBytes, currentFrameId, mayEvict)) return null;
        ensureSharedQuadIbo(quadCount, currentFrameId);

        ByteBuffer buf = ByteBuffer.allocateDirect((int) vboBytes).order(ByteOrder.nativeOrder());
        for (int c = 0; c < cubes.size(); c++) {
            ModelPart.Cube cube = cubes.get(c);
            if (cube == null) continue;
            if (SodiumGpuCompat.emitSodiumCuboidVertices(cube, buf)) {
                continue;
            }
            if (cube.polygons == null) continue;
            for (int p = 0; p < cube.polygons.length; p++) {
                ModelPart.Polygon poly = cube.polygons[p];
                Vector3fc n = poly.normal();
                int packedNormal = SodiumGpuCompat.packNormal(n);
                ModelPart.Vertex[] verts = poly.vertices();
                for (int v = 0; v < 4; v++) {
                    ModelPart.Vertex mv = verts[v];
                    buf.putFloat(mv.worldX());
                    buf.putFloat(mv.worldY());
                    buf.putFloat(mv.worldZ());
                    buf.putFloat(0f);
                    buf.putFloat(0f);
                    buf.putFloat(0f);
                    buf.putFloat(mv.u());
                    buf.putFloat(mv.v());
                    buf.putInt(packedNormal);
                }
            }
        }
        buf.flip();

        GpuDevice device = RenderSystem.getDevice();
        GpuBuffer vbo = device.createBuffer(() -> "fellesopt-modelpart-vbo",
            GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_COPY_DST, buf);
        MeshEntry entry = new MeshEntry(part, generation, vbo, quadCount, vboBytes, currentFrameId);
        IdentityKey newKey = key != null ? key : new IdentityKey(part);
        keyCache.put(part, newKey);
        lru.put(newKey, entry);
        staticGpuBytes += vboBytes;
        if (staticGpuBytes > peakStaticGpuBytes) peakStaticGpuBytes = staticGpuBytes;
        uploads++;
        return entry;
    }

    public GpuBuffer sharedQuadIbo() {
        return sharedQuadIbo;
    }

    private boolean ensureBudget(long incomingBytes, long currentFrameId, boolean mayEvict) {
        if (lru.size() < MAX_ENTRIES && staticGpuBytes + incomingBytes <= MAX_STATIC_GPU_BYTES) {
            return true;
        }
        if (!mayEvict) return false;
        Iterator<Map.Entry<IdentityKey, MeshEntry>> it = lru.entrySet().iterator();
        while (it.hasNext() && (lru.size() >= MAX_ENTRIES || staticGpuBytes + incomingBytes > MAX_STATIC_GPU_BYTES)) {
            Map.Entry<IdentityKey, MeshEntry> oldest = it.next();
            MeshEntry entry = oldest.getValue();
            if (entry.lastUsedFrame == currentFrameId) continue; // never evict pinned current-frame mesh
            it.remove();
            keyCache.remove(entry.part);
            staticGpuBytes -= entry.gpuBytes;
            retirementOwner.retireBuffer(entry.vertexBuffer, entry.gpuBytes, currentFrameId);
            evictions++;
        }
        return lru.size() < MAX_ENTRIES && staticGpuBytes + incomingBytes <= MAX_STATIC_GPU_BYTES;
    }

    private void ensureSharedQuadIbo(int requiredQuads, long currentFrameId) {
        if (sharedQuadIbo != null && sharedQuadIboQuads >= requiredQuads) return;
        int nextQuads = Math.min(MAX_QUADS_PER_PART, Math.max(requiredQuads, Math.max(256, sharedQuadIboQuads * 2)));
        ByteBuffer ibuf = ByteBuffer.allocateDirect(nextQuads * 6 * 2).order(ByteOrder.nativeOrder());
        for (int q = 0; q < nextQuads; q++) {
            int base = q * 4;
            ibuf.putShort((short) base);
            ibuf.putShort((short) (base + 1));
            ibuf.putShort((short) (base + 2));
            ibuf.putShort((short) (base + 2));
            ibuf.putShort((short) (base + 3));
            ibuf.putShort((short) base);
        }
        ibuf.flip();
        if (sharedQuadIbo != null) {
            long oldBytes = (long) sharedQuadIboQuads * 6L * 2L;
            staticGpuBytes -= oldBytes;
            retirementOwner.retireBuffer(sharedQuadIbo, oldBytes, currentFrameId);
        }
        GpuDevice device = RenderSystem.getDevice();
        sharedQuadIbo = device.createBuffer(() -> "fellesopt-modelpart-ibo",
            GpuBuffer.USAGE_INDEX | GpuBuffer.USAGE_COPY_DST, ibuf);
        sharedQuadIboQuads = nextQuads;
        staticGpuBytes += (long) nextQuads * 6L * 2L;
        if (staticGpuBytes > peakStaticGpuBytes) peakStaticGpuBytes = staticGpuBytes;
    }

    public void invalidateGeneration(long currentFrameId) {
        generation++;
        for (MeshEntry entry : lru.values()) {
            staticGpuBytes -= entry.gpuBytes;
            retirementOwner.retireBuffer(entry.vertexBuffer, entry.gpuBytes, currentFrameId);
        }
        lru.clear();
        keyCache.clear();
    }

    public int entries() { return lru.size(); }
    public long staticGpuBytes() { return staticGpuBytes; }
    public long peakStaticGpuBytes() { return peakStaticGpuBytes; }
    public long hits() { return hits; }
    public long misses() { return misses; }
    public long uploads() { return uploads; }
    public long evictions() { return evictions; }

    @Override
    public void close() {
        for (MeshEntry entry : lru.values()) {
            if (entry.vertexBuffer != null && !entry.vertexBuffer.isClosed()) entry.vertexBuffer.close();
        }
        lru.clear();
        keyCache.clear();
        if (sharedQuadIbo != null && !sharedQuadIbo.isClosed()) sharedQuadIbo.close();
        sharedQuadIbo = null;
        sharedQuadIboQuads = 0;
        staticGpuBytes = 0L;
    }
}
