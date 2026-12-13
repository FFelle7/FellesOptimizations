package dev.felle.optimizations.render.particle;

import dev.felle.optimizations.render.ParticleLightCache;
import dev.felle.optimizations.render.gpu.GpuInstancedItemRenderer;
import dev.felle.optimizations.render.gpu.InstancedParticlePipeline;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Locale;
import net.minecraft.client.Camera;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.state.level.QuadParticleRenderState;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.BlockPos;
import net.minecraft.util.ARGB;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import org.joml.Quaternionf;
import org.joml.Vector3dc;

/**
 * Opt-in data-oriented Structure-of-Arrays (SoA) simulation lane for exact {@code SuspendedTownParticle} instances (P1).
 *
 * <p>Preserves every bit of vanilla double-precision AABB simulation arithmetic ({@code AABB.move}, center-from-bounds
 * {@code (minX + maxX) / 2.0}, {@code minY}, {@code (minZ + maxZ) / 2.0}, post-decrement lifetime expiration, and
 * {@code 0.99} double velocity damping) while eliminating per-particle heap objects, per-tick {@code AABB} allocations,
 * per-frame {@code Quaternionf}/{@code BlockPos} allocations, and {@code ArrayDeque} O(N^2) interior-death shifts via
 * stable O(N) linear compaction.
 *
 * <p>Bounded strictly at {@value #MAX_CAPACITY} particles (~2.3 MiB peak CPU payload, well under the 8 MiB M12 cap)
 * and obeys the exact shared {@code SINGLE_QUADS} 12,288 / 16,384 admission probability formula.
 */
public final class PackedTownParticles {
    public static final String PROPERTY = "fellesopt.packedParticles";
    public static final int MAX_CAPACITY = 16384;
    public static final int SOFT_LIMIT = 12288;
    public static final int INITIAL_CAPACITY = 256;
    private static final int BYTES_PER_SLOT = 15 * 8 + 2 * 4 + 4 + 8; // 15 doubles, 2 ints, 1 float, 1 ref (~140 B)

    private static final ThreadLocal<Integer> NON_ESCAPING_DEPTH = ThreadLocal.withInitial(() -> 0);

    // Optional Sodium animated sprite tracker so GPU-animated sprites stay active identically to TextureSheetParticleMixin
    private static final Method SODIUM_MARK_SPRITE_ACTIVE = resolveSodiumSpriteTracker();

    private static Method resolveSodiumSpriteTracker() {
        try {
            Class<?> cls = Class.forName("net.caffeinemc.mods.sodium.api.texture.SpriteUtil");
            return cls.getMethod("markSpriteActive", TextureAtlasSprite.class);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static void enterNonEscapingSpawn() {
        NON_ESCAPING_DEPTH.set(NON_ESCAPING_DEPTH.get() + 1);
    }

    public static void exitNonEscapingSpawn() {
        int next = NON_ESCAPING_DEPTH.get() - 1;
        if (next <= 0) NON_ESCAPING_DEPTH.remove();
        else NON_ESCAPING_DEPTH.set(next);
    }

    public static boolean isNonEscapingSpawn() {
        return NON_ESCAPING_DEPTH.get() > 0;
    }

    /** Exact vanilla {@code ParticleGroup.add} shared group admission formula. */
    public static boolean shouldAdmit(int totalGroupSize, RandomSource engineRandom) {
        if (totalGroupSize >= MAX_CAPACITY) return false;
        if (totalGroupSize >= SOFT_LIMIT) {
            float f = (float) (MAX_CAPACITY - totalGroupSize) / 4096.0F;
            return engineRandom.nextFloat() < f * f;
        }
        return true;
    }

    /** Accessor tag implemented by {@code ParticlePackedTagMixin} on {@code Particle}. */
    public interface NonEscapingTag {
        boolean fellesopt$isNonEscaping();
        void fellesopt$setNonEscaping(boolean nonEscaping);
    }

    private int capacity;
    private int count;
    private int nextSlotId;

    // Contiguous double-precision simulation columns matching Particle fields bit-for-bit
    private double[] x, y, z;
    private double[] xo, yo, zo;
    private double[] minX, minY, minZ, maxX, maxY, maxZ;
    private double[] xd, yd, zd;
    private int[] lifetime;
    private int[] argb;
    private float[] quadSize;
    private TextureAtlasSprite[] sprites;
    private int[] slotIds;

    private final BlockPos.MutableBlockPos scratchPos = new BlockPos.MutableBlockPos();
    private final Quaternionf scratchRot = new Quaternionf();

    // Counters
    private long admitted;
    private long expired;
    private long compactions;
    private long extracted;
    private long lightQueries;
    private int peakCount;

    public PackedTownParticles() {
        allocate(INITIAL_CAPACITY);
    }

    private void allocate(int cap) {
        this.capacity = cap;
        this.x = new double[cap];
        this.y = new double[cap];
        this.z = new double[cap];
        this.xo = new double[cap];
        this.yo = new double[cap];
        this.zo = new double[cap];
        this.minX = new double[cap];
        this.minY = new double[cap];
        this.minZ = new double[cap];
        this.maxX = new double[cap];
        this.maxY = new double[cap];
        this.maxZ = new double[cap];
        this.xd = new double[cap];
        this.yd = new double[cap];
        this.zd = new double[cap];
        this.lifetime = new int[cap];
        this.argb = new int[cap];
        this.quadSize = new float[cap];
        this.sprites = new TextureAtlasSprite[cap];
        this.slotIds = new int[cap];
    }

    private boolean ensureCapacity(int needed) {
        if (needed <= capacity) return true;
        if (needed > MAX_CAPACITY) return false;
        int next = Math.min(MAX_CAPACITY, Math.max(needed, capacity * 2));
        x = Arrays.copyOf(x, next);
        y = Arrays.copyOf(y, next);
        z = Arrays.copyOf(z, next);
        xo = Arrays.copyOf(xo, next);
        yo = Arrays.copyOf(yo, next);
        zo = Arrays.copyOf(zo, next);
        minX = Arrays.copyOf(minX, next);
        minY = Arrays.copyOf(minY, next);
        minZ = Arrays.copyOf(minZ, next);
        maxX = Arrays.copyOf(maxX, next);
        maxY = Arrays.copyOf(maxY, next);
        maxZ = Arrays.copyOf(maxZ, next);
        xd = Arrays.copyOf(xd, next);
        yd = Arrays.copyOf(yd, next);
        zd = Arrays.copyOf(zd, next);
        lifetime = Arrays.copyOf(lifetime, next);
        argb = Arrays.copyOf(argb, next);
        quadSize = Arrays.copyOf(quadSize, next);
        sprites = Arrays.copyOf(sprites, next);
        slotIds = Arrays.copyOf(slotIds, next);
        capacity = next;
        return true;
    }

    /** Appends one already-initialized particle record into the SoA lane. Returns false only if at hard cap. */
    public boolean append(
        double px, double py, double pz,
        double ox, double oy, double oz,
        double bMinX, double bMinY, double bMinZ,
        double bMaxX, double bMaxY, double bMaxZ,
        double vx, double vy, double vz,
        int life, float size, float alpha, float r, float g, float b,
        TextureAtlasSprite sprite
    ) {
        if (!ensureCapacity(count + 1)) return false;
        int i = count++;
        x[i] = px; y[i] = py; z[i] = pz;
        xo[i] = ox; yo[i] = oy; zo[i] = oz;
        minX[i] = bMinX; minY[i] = bMinY; minZ[i] = bMinZ;
        maxX[i] = bMaxX; maxY[i] = bMaxY; maxZ[i] = bMaxZ;
        xd[i] = vx; yd[i] = vy; zd[i] = vz;
        lifetime[i] = life;
        quadSize[i] = size;
        argb[i] = ARGB.colorFromFloat(alpha, r, g, b);
        sprites[i] = sprite;
        slotIds[i] = ++nextSlotId;
        admitted++;
        if (count > peakCount) peakCount = count;
        return true;
    }

    /**
     * Advances all live particles by one game tick with exact {@code SuspendedTownParticle.tick()} double-precision
     * AABB arithmetic and O(N) stable survivor compaction.
     */
    public void tick() {
        int n = count;
        if (n == 0) return;
        int write = 0;
        double[] lx = x, ly = y, lz = z;
        double[] lxo = xo, lyo = yo, lzo = zo;
        double[] bMinX = minX, bMinY = minY, bMinZ = minZ;
        double[] bMaxX = maxX, bMaxY = maxY, bMaxZ = maxZ;
        double[] lxd = xd, lyd = yd, lzd = zd;
        int[] life = lifetime;
        int[] col = argb;
        float[] sz = quadSize;
        TextureAtlasSprite[] spr = sprites;
        int[] ids = slotIds;

        for (int read = 0; read < n; read++) {
            // Exact SuspendedTownParticle.tick(): copy previous, post-decrement lifetime
            double curX = lx[read];
            double curY = ly[read];
            double curZ = lz[read];
            int rem = life[read];
            if (rem <= 0) {
                expired++;
                continue;
            }
            int nextLife = rem - 1;
            double vx = lxd[read];
            double vy = lyd[read];
            double vz = lzd[read];

            // Exact AABB.move(xd, yd, zd) + setLocationFromBoundingbox()
            double nMinX = bMinX[read] + vx;
            double nMinY = bMinY[read] + vy;
            double nMinZ = bMinZ[read] + vz;
            double nMaxX = bMaxX[read] + vx;
            double nMaxY = bMaxY[read] + vy;
            double nMaxZ = bMaxZ[read] + vz;

            double nx = (nMinX + nMaxX) / 2.0;
            double ny = nMinY;
            double nz = (nMinZ + nMaxZ) / 2.0;

            lxo[write] = curX;
            lyo[write] = curY;
            lzo[write] = curZ;
            lx[write] = nx;
            ly[write] = ny;
            lz[write] = nz;
            bMinX[write] = nMinX;
            bMinY[write] = nMinY;
            bMinZ[write] = nMinZ;
            bMaxX[write] = nMaxX;
            bMaxY[write] = nMaxY;
            bMaxZ[write] = nMaxZ;
            lxd[write] = vx * 0.99;
            lyd[write] = vy * 0.99;
            lzd[write] = vz * 0.99;
            life[write] = nextLife;
            if (write != read) {
                col[write] = col[read];
                sz[write] = sz[read];
                spr[write] = spr[read];
                ids[write] = ids[read];
            }
            write++;
        }
        if (write < n) {
            Arrays.fill(spr, write, n, null);
            compactions++;
        }
        count = write;
    }

    /** Extracts all frustum-visible packed particles into {@code state} using {@code Layer.OPAQUE}. */
    public void extract(QuadParticleRenderState state, ClientLevel level, Frustum frustum, Camera camera, float partialTick) {
        int n = count;
        if (n == 0 || level == null) return;
        SingleQuadParticle.FacingCameraMode.LOOKAT_XYZ.setRotation(scratchRot, camera, partialTick);
        float qx = scratchRot.x, qy = scratchRot.y, qz = scratchRot.z, qw = scratchRot.w;
        var camPos = camera.position();
        double camX = camPos.x(), camY = camPos.y(), camZ = camPos.z();
        double pt = partialTick;
        boolean useLightCache = ParticleLightCache.active(level);
        BlockPos.MutableBlockPos pos = scratchPos;
        SingleQuadParticle.Layer layer = SingleQuadParticle.Layer.OPAQUE;

        double[] lx = x, ly = y, lz = z;
        double[] lxo = xo, lyo = yo, lzo = zo;
        int[] col = argb;
        float[] sz = quadSize;
        TextureAtlasSprite[] spr = sprites;
        Method markSprite = SODIUM_MARK_SPRITE_ACTIVE;

        for (int i = 0; i < n; i++) {
            double px = lx[i], py = ly[i], pz = lz[i];
            if (!frustum.pointInFrustum(px, py, pz)) continue;
            TextureAtlasSprite sprite = spr[i];
            if (sprite == null) continue;
            if (markSprite != null) {
                try { markSprite.invoke(null, sprite); } catch (Throwable ignored) {}
            }
            float rx = (float) (Mth.lerp(pt, lxo[i], px) - camX);
            float ry = (float) (Mth.lerp(pt, lyo[i], py) - camY);
            float rz = (float) (Mth.lerp(pt, lzo[i], pz) - camZ);
            pos.set(Mth.floor(px), Mth.floor(py), Mth.floor(pz));
            int light = 0;
            if (level.hasChunkAt(pos)) {
                lightQueries++;
                if (useLightCache) {
                    long key = pos.asLong();
                    int cached = ParticleLightCache.find(key);
                    if (cached >= 0) {
                        light = cached;
                    } else {
                        light = LightCoordsUtil.getLightCoords(level, pos);
                        ParticleLightCache.store(key, light);
                    }
                } else {
                    light = LightCoordsUtil.getLightCoords(level, pos);
                }
            }
            state.add(layer, rx, ry, rz, qx, qy, qz, qw, sz[i],
                sprite.getU0(), sprite.getU1(), sprite.getV0(), sprite.getV1(),
                col[i], light);
            extracted++;
        }
    }

    /** Zero-copy direct stream from SoA columns straight into GPU 56 B/instance staging buffer. */
    public int streamDirectToGpu(ByteBuffer dst, int offsetBytes, int maxWrite,
                                 ClientLevel level, Frustum frustum, Camera camera, float partialTick) {
        int n = count;
        if (n == 0 || level == null || maxWrite <= 0) return 0;
        SingleQuadParticle.FacingCameraMode.LOOKAT_XYZ.setRotation(scratchRot, camera, partialTick);
        float qx = scratchRot.x, qy = scratchRot.y, qz = scratchRot.z, qw = scratchRot.w;
        var camPos = camera.position();
        double camX = camPos.x(), camY = camPos.y(), camZ = camPos.z();
        double pt = partialTick;
        boolean useLightCache = ParticleLightCache.active(level);
        BlockPos.MutableBlockPos pos = scratchPos;
        double[] lx = x, ly = y, lz = z;
        double[] lxo = xo, lyo = yo, lzo = zo;
        int[] col = argb;
        float[] sz = quadSize;
        TextureAtlasSprite[] spr = sprites;
        Method markSprite = SODIUM_MARK_SPRITE_ACTIVE;

        int written = 0;
        int off = offsetBytes;
        for (int i = 0; i < n && written < maxWrite; i++) {
            double px = lx[i], py = ly[i], pz = lz[i];
            if (!frustum.pointInFrustum(px, py, pz)) continue;
            TextureAtlasSprite sprite = spr[i];
            if (sprite == null) continue;
            if (markSprite != null) {
                try { markSprite.invoke(null, sprite); } catch (Throwable ignored) {}
            }
            float rx = (float) (Mth.lerp(pt, lxo[i], px) - camX);
            float ry = (float) (Mth.lerp(pt, lyo[i], py) - camY);
            float rz = (float) (Mth.lerp(pt, lzo[i], pz) - camZ);
            pos.set(Mth.floor(px), Mth.floor(py), Mth.floor(pz));
            int light = 0;
            if (level.hasChunkAt(pos)) {
                lightQueries++;
                if (useLightCache) {
                    long key = pos.asLong();
                    int cached = ParticleLightCache.find(key);
                    if (cached >= 0) {
                        light = cached;
                    } else {
                        light = LightCoordsUtil.getLightCoords(level, pos);
                        ParticleLightCache.store(key, light);
                    }
                } else {
                    light = LightCoordsUtil.getLightCoords(level, pos);
                }
            }
            dst.putFloat(off, rx);
            dst.putFloat(off + 4, ry);
            dst.putFloat(off + 8, rz);
            dst.putFloat(off + 12, qx);
            dst.putFloat(off + 16, qy);
            dst.putFloat(off + 20, qz);
            dst.putFloat(off + 24, qw);
            dst.putFloat(off + 28, sz[i]);
            dst.putFloat(off + 32, sprite.getU0());
            dst.putFloat(off + 36, sprite.getU1());
            dst.putFloat(off + 40, sprite.getV0());
            dst.putFloat(off + 44, sprite.getV1());
            dst.putInt(off + 48, GpuInstancedItemRenderer.argbToAbgr(col[i]));
            dst.putInt(off + 52, light);
            off += InstancedParticlePipeline.INSTANCE_STRIDE;
            written++;
            extracted++;
        }
        return written;
    }

    public void clear() {
        if (count > 0) {
            Arrays.fill(sprites, 0, count, null);
            count = 0;
        }
    }

    public int size() { return count; }
    public boolean isEmpty() { return count == 0; }
    public int capacity() { return capacity; }
    public long estimatedBytes() { return (long) capacity * BYTES_PER_SLOT; }
    public long admitted() { return admitted; }
    public long expired() { return expired; }
    public long compactions() { return compactions; }
    public long extracted() { return extracted; }

    // Read-only test accessors for bit-exact differential verification
    public double x(int i) { return x[i]; }
    public double y(int i) { return y[i]; }
    public double z(int i) { return z[i]; }
    public double xo(int i) { return xo[i]; }
    public double yo(int i) { return yo[i]; }
    public double zo(int i) { return zo[i]; }
    public double minX(int i) { return minX[i]; }
    public double minY(int i) { return minY[i]; }
    public double minZ(int i) { return minZ[i]; }
    public double maxX(int i) { return maxX[i]; }
    public double maxY(int i) { return maxY[i]; }
    public double maxZ(int i) { return maxZ[i]; }
    public double xd(int i) { return xd[i]; }
    public double yd(int i) { return yd[i]; }
    public double zd(int i) { return zd[i]; }
    public int lifetime(int i) { return lifetime[i]; }
    public int argb(int i) { return argb[i]; }
    public float quadSize(int i) { return quadSize[i]; }
    public int slotId(int i) { return slotIds[i]; }

    public String summary() {
        return String.format(Locale.ROOT,
            "PackedTownParticles: live=%d peak=%d cap=%d bytes=%d admitted=%d expired=%d compactions=%d extracted=%d light_queries=%d",
            count, peakCount, capacity, estimatedBytes(), admitted, expired, compactions, extracted, lightQueries);
    }
}
