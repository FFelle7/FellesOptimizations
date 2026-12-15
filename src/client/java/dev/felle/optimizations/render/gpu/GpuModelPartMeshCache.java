package dev.felle.optimizations.render.gpu;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import dev.felle.optimizations.mixin.render.gpumodel.ModelPartGpuAccessor;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import net.minecraft.client.model.geom.ModelPart;
import org.joml.Vector3fc;

/**
 * Bounded generation-scoped static GPU vertex cache for {@link ModelPart} cuboid meshes (XG-5 / H1).
 *
 * <p>Each {@link ModelPart}'s immutable {@code List<ModelPart.Cube>} is baked once in local part space (36 B/vertex:
 * {@code CubeOrigin, CubeDelta, UV0, LocalNormal}) and reused across every entity instance and frame until resource reload or world
 * disconnect. Evicted or invalidated buffers are retired via {@link FencedInstanceRing} so GPU buffers are never
 * destroyed while in flight.
 */
public final class GpuModelPartMeshCache implements AutoCloseable {
    public static final int MAX_ENTRIES = 2048;
    public static final long MAX_STATIC_GPU_BYTES = 4L * 1024L * 1024L;
    public static final int MAX_QUADS_PER_PART = 10_000;
    private static final int INDEX_BYTES_PER_QUAD = 6 * Short.BYTES;

    // The device and the transformed ModelPart accessor are needed only on a cache miss.
    interface MeshSource {
        List<ModelPart.Cube> cubes(ModelPart part);
        GpuBuffer vertexBuffer(ByteBuffer data);
        GpuBuffer indexBuffer(ByteBuffer data);
    }

    private static final MeshSource RENDER = new MeshSource() {
        @Override public List<ModelPart.Cube> cubes(ModelPart part) {
            return ((ModelPartGpuAccessor) (Object) part).fellesopt$cubes();
        }
        @Override public GpuBuffer vertexBuffer(ByteBuffer data) {
            return RenderSystem.getDevice().createBuffer(() -> "fellesopt-modelpart-vbo",
                GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_COPY_DST, data);
        }
        @Override public GpuBuffer indexBuffer(ByteBuffer data) {
            return RenderSystem.getDevice().createBuffer(() -> "fellesopt-modelpart-ibo",
                GpuBuffer.USAGE_INDEX | GpuBuffer.USAGE_COPY_DST, data);
        }
    };

    public static final class MeshEntry {
        final ModelPart part;
        final long generation;
        final GpuBuffer vertexBuffer;
        final int quadCount;
        final int indexCount;
        final long gpuBytes;
        long lastUsedFrame;
        // An immutable view, held no longer than its owning mesh. No new GPU allocation or close.
        GpuBufferSlice staticSlice;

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
    private final MeshSource source;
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
        this(retirementOwner, RENDER);
    }

    GpuModelPartMeshCache(FencedInstanceRing retirementOwner, MeshSource source) {
        this.retirementOwner = retirementOwner;
        this.source = source;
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
            if (existing != null) {
                // A failed invalidation still owns this stale buffer until retirement succeeds.
                // Do not return it or replace its only cache reference on a later miss.
                if (existing.generation != generation) return null;
                // Shadow and reflection frame numbers are independent of main-frame pins.
                if (mayEvict) existing.lastUsedFrame = currentFrameId;
                hits++;
                return existing;
            }
        }
        misses++;
        List<ModelPart.Cube> cubes = source.cubes(part);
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
        int nextQuads = sharedQuadIboQuads;
        if (quadCount > nextQuads) {
            nextQuads = Math.min(MAX_QUADS_PER_PART, Math.max(quadCount, Math.max(256, nextQuads * 2)));
        }
        // Live bytes already include the old IBO. Pending retirements belong to the ring.
        long indexGrowth = (long) (nextQuads - sharedQuadIboQuads) * INDEX_BYTES_PER_QUAD;
        if (vboBytes + indexGrowth > MAX_STATIC_GPU_BYTES) return null;
        if (!ensureBudget(vboBytes + indexGrowth, currentFrameId, mayEvict)) return null;
        if (indexGrowth != 0L) replaceSharedQuadIbo(nextQuads, currentFrameId);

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

        GpuBuffer vbo = Objects.requireNonNull(source.vertexBuffer(buf), "Missing model vertex buffer");
        MeshEntry entry = new MeshEntry(part, generation, vbo, quadCount, vboBytes,
                mayEvict ? currentFrameId : Long.MIN_VALUE);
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
            // A failed fence creation must leave this mesh owned and charged to the cache.
            retirementOwner.retireBuffer(entry.vertexBuffer, entry.gpuBytes, currentFrameId);
            it.remove();
            keyCache.remove(entry.part);
            staticGpuBytes -= entry.gpuBytes;
            evictions++;
        }
        return lru.size() < MAX_ENTRIES && staticGpuBytes + incomingBytes <= MAX_STATIC_GPU_BYTES;
    }

    private void replaceSharedQuadIbo(int nextQuads, long currentFrameId) {
        int nextBytes = nextQuads * INDEX_BYTES_PER_QUAD;
        ByteBuffer ibuf = ByteBuffer.allocateDirect(nextBytes).order(ByteOrder.nativeOrder());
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
        // Build first. A failed upload must never enqueue the still-published index buffer.
        long oldBytes = (long) sharedQuadIboQuads * INDEX_BYTES_PER_QUAD;
        sharedQuadIbo = retirementOwner.replaceIndexBuffer(sharedQuadIbo, oldBytes,
                source.indexBuffer(ibuf), nextBytes, currentFrameId);
        sharedQuadIboQuads = nextQuads;
        staticGpuBytes += nextBytes - oldBytes;
        if (staticGpuBytes > peakStaticGpuBytes) peakStaticGpuBytes = staticGpuBytes;
    }

    public void invalidateGeneration(long currentFrameId) {
        generation++;
        // Invalidate all entries immediately, but transfer ownership one successful fence at a time.
        // A retry only sees entries that are still live and charged here.
        Iterator<MeshEntry> it = lru.values().iterator();
        while (it.hasNext()) {
            MeshEntry entry = it.next();
            retirementOwner.retireBuffer(entry.vertexBuffer, entry.gpuBytes, currentFrameId);
            it.remove();
            keyCache.remove(entry.part);
            staticGpuBytes -= entry.gpuBytes;
        }
    }

    long generation() { return generation; }
    public int entries() { return lru.size(); }
    public long staticGpuBytes() { return staticGpuBytes; }
    public long peakStaticGpuBytes() { return peakStaticGpuBytes; }
    public long hits() { return hits; }
    public long misses() { return misses; }
    public long uploads() { return uploads; }
    public long evictions() { return evictions; }

    @Override
    public void close() {
        generation++;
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
