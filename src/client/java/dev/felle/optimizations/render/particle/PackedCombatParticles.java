package dev.felle.optimizations.render.particle;

import dev.felle.optimizations.render.ParticleLightCache;
import dev.felle.optimizations.render.gpu.GpuInstancedItemRenderer;
import dev.felle.optimizations.render.gpu.InstancedParticlePipeline;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.Camera;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.particle.SpriteSet;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.state.level.QuadParticleRenderState;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.BlockPos;
import net.minecraft.util.ARGB;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import org.joml.Quaternionf;

/**
 * Data-oriented Structure-of-Arrays (SoA) simulation lane for combat, totem, and explosion particles (P1-Extended).
 *
 * <p>Covers exact non-escaping instances of:
 * <ul>
 *   <li>{@code CritParticle} ({@link #KIND_CRIT}): combat crits, enchanted hits, damage indicator hearts
 *       ({@code hasPhysics=false}, {@code gravity=0.5}, {@code friction=0.7}, color decay {@code g*=0.96, b*=0.9},
 *       age-ramped quad size, {@code Layer.OPAQUE}).
 *   <li>{@code TotemParticle} ({@link #KIND_TOTEM}): totem-of-undying bursts ({@code hasPhysics=true} with O(1)
 *       air-section collision fast-path + exact {@code Entity.collideBoundingBox} fallback, {@code gravity=1.25},
 *       {@code friction=0.6}, full-bright {@code 0xF000F0}, age-dependent alpha fade, {@code SpriteSet.get(age, life)},
 *       {@code Layer.TRANSLUCENT}).
 *   <li>{@code ExplodeParticle} ({@link #KIND_EXPLODE}): explosions/smoke puffs ({@code hasPhysics=true} with O(1)
 *       air-section fast-path + exact collision fallback, {@code gravity=-0.1}, {@code friction=0.9},
 *       {@code SpriteSet.get(age, life)}, {@code Layer.OPAQUE}).
 * </ul>
 *
 * <p>Supports both standard {@link QuadParticleRenderState} extraction and zero-copy direct streaming into
 * {@link dev.felle.optimizations.render.gpu.GpuInstancedParticleRenderer} staging buffers.
 */
public final class PackedCombatParticles {
    public static final byte KIND_CRIT = 1;
    public static final byte KIND_TOTEM = 2;
    public static final byte KIND_EXPLODE = 3;

    public static final int MAX_CAPACITY = PackedTownParticles.MAX_CAPACITY;
    public static final int INITIAL_CAPACITY = 256;
    private static final double MAX_COLLISION_VEL_SQ = 100.0;
    private static final double STOP_EPSILON = (double) 1.0E-5F; // Exact MC Particle.move float->double constant
    private static final int FULL_BRIGHT = 15728880; // 0xF000F0

    private static final Method SODIUM_MARK_SPRITE_ACTIVE = resolveSodiumSpriteTracker();

    private static Method resolveSodiumSpriteTracker() {
        try {
            Class<?> cls = Class.forName("net.caffeinemc.mods.sodium.api.texture.SpriteUtil");
            return cls.getMethod("markSpriteActive", TextureAtlasSprite.class);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private int capacity;
    private int count;
    private int opaqueCount;
    private int translucentCount;

    private byte[] kind;
    private byte[] flags; // bit 0: hasPhysics, bit 1: onGround, bit 2: stoppedByCollision
    private double[] x, y, z;
    private double[] xo, yo, zo;
    private double[] minX, minY, minZ, maxX, maxY, maxZ;
    private double[] xd, yd, zd;
    private float[] gravity, friction, quadSize;
    private float[] rCol, gCol, bCol, alpha;
    private int[] age, lifetime;
    private TextureAtlasSprite[] sprites;
    private SpriteSet[] spriteSets;

    private final BlockPos.MutableBlockPos scratchPos = new BlockPos.MutableBlockPos();
    private final Quaternionf scratchRot = new Quaternionf();

    // Counters
    private long admittedCrit;
    private long admittedTotem;
    private long admittedExplode;
    private long expired;
    private long airFastMoves;
    private long collidedMoves;
    private long directGpuStreamed;
    private int peakCount;

    public PackedCombatParticles() {
        allocate(INITIAL_CAPACITY);
    }

    private void allocate(int cap) {
        this.capacity = cap;
        this.kind = new byte[cap];
        this.flags = new byte[cap];
        this.x = new double[cap]; this.y = new double[cap]; this.z = new double[cap];
        this.xo = new double[cap]; this.yo = new double[cap]; this.zo = new double[cap];
        this.minX = new double[cap]; this.minY = new double[cap]; this.minZ = new double[cap];
        this.maxX = new double[cap]; this.maxY = new double[cap]; this.maxZ = new double[cap];
        this.xd = new double[cap]; this.yd = new double[cap]; this.zd = new double[cap];
        this.gravity = new float[cap]; this.friction = new float[cap]; this.quadSize = new float[cap];
        this.rCol = new float[cap]; this.gCol = new float[cap]; this.bCol = new float[cap]; this.alpha = new float[cap];
        this.age = new int[cap]; this.lifetime = new int[cap];
        this.sprites = new TextureAtlasSprite[cap];
        this.spriteSets = new SpriteSet[cap];
    }

    private boolean ensureCapacity(int needed) {
        if (needed <= capacity) return true;
        if (needed > MAX_CAPACITY) return false;
        int next = Math.min(MAX_CAPACITY, Math.max(needed, capacity * 2));
        kind = Arrays.copyOf(kind, next);
        flags = Arrays.copyOf(flags, next);
        x = Arrays.copyOf(x, next); y = Arrays.copyOf(y, next); z = Arrays.copyOf(z, next);
        xo = Arrays.copyOf(xo, next); yo = Arrays.copyOf(yo, next); zo = Arrays.copyOf(zo, next);
        minX = Arrays.copyOf(minX, next); minY = Arrays.copyOf(minY, next); minZ = Arrays.copyOf(minZ, next);
        maxX = Arrays.copyOf(maxX, next); maxY = Arrays.copyOf(maxY, next); maxZ = Arrays.copyOf(maxZ, next);
        xd = Arrays.copyOf(xd, next); yd = Arrays.copyOf(yd, next); zd = Arrays.copyOf(zd, next);
        gravity = Arrays.copyOf(gravity, next); friction = Arrays.copyOf(friction, next); quadSize = Arrays.copyOf(quadSize, next);
        rCol = Arrays.copyOf(rCol, next); gCol = Arrays.copyOf(gCol, next); bCol = Arrays.copyOf(bCol, next); alpha = Arrays.copyOf(alpha, next);
        age = Arrays.copyOf(age, next); lifetime = Arrays.copyOf(lifetime, next);
        sprites = Arrays.copyOf(sprites, next);
        spriteSets = Arrays.copyOf(spriteSets, next);
        capacity = next;
        return true;
    }

    public boolean append(
        byte particleKind, boolean hasPhysics, boolean onGround, boolean stoppedByCollision,
        double px, double py, double pz, double ox, double oy, double oz,
        double bMinX, double bMinY, double bMinZ, double bMaxX, double bMaxY, double bMaxZ,
        double vx, double vy, double vz,
        float grav, float fric, float size,
        float r, float g, float b, float a,
        int curAge, int life,
        TextureAtlasSprite sprite, SpriteSet spriteSet
    ) {
        if (!ensureCapacity(count + 1)) return false;
        int i = count++;
        kind[i] = particleKind;
        flags[i] = (byte) ((hasPhysics ? 1 : 0) | (onGround ? 2 : 0) | (stoppedByCollision ? 4 : 0));
        x[i] = px; y[i] = py; z[i] = pz;
        xo[i] = ox; yo[i] = oy; zo[i] = oz;
        minX[i] = bMinX; minY[i] = bMinY; minZ[i] = bMinZ;
        maxX[i] = bMaxX; maxY[i] = bMaxY; maxZ[i] = bMaxZ;
        xd[i] = vx; yd[i] = vy; zd[i] = vz;
        gravity[i] = grav; friction[i] = fric; quadSize[i] = size;
        rCol[i] = r; gCol[i] = g; bCol[i] = b; alpha[i] = a;
        age[i] = curAge; lifetime[i] = life;
        sprites[i] = sprite;
        spriteSets[i] = spriteSet;
        if (particleKind == KIND_TOTEM) {
            translucentCount++;
            admittedTotem++;
        } else {
            opaqueCount++;
            if (particleKind == KIND_CRIT) admittedCrit++;
            else admittedExplode++;
        }
        if (count > peakCount) peakCount = count;
        return true;
    }

    /**
     * Advances all live Crit, Totem, and Explode particles by one game tick preserving exact double-precision
     * vanilla physics, collision, sprite animation, alpha fade, and color decay.
     */
    public void tick(ClientLevel level) {
        int n = count;
        if (n == 0) return;
        int write = 0;
        int newOpaque = 0;
        int newTranslucent = 0;

        byte[] lk = kind, lf = flags;
        double[] lx = x, ly = y, lz = z;
        double[] lxo = xo, lyo = yo, lzo = zo;
        double[] bMinX = minX, bMinY = minY, bMinZ = minZ;
        double[] bMaxX = maxX, bMaxY = maxY, bMaxZ = maxZ;
        double[] lxd = xd, lyd = yd, lzd = zd;
        float[] lgrav = gravity, lfric = friction, lsz = quadSize;
        float[] lr = rCol, lg = gCol, lb = bCol, la = alpha;
        int[] lage = age, llife = lifetime;
        TextureAtlasSprite[] lspr = sprites;
        SpriteSet[] lsets = spriteSets;

        for (int read = 0; read < n; read++) {
            double curX = lx[read], curY = ly[read], curZ = lz[read];
            int curAge = lage[read];
            int life = llife[read];
            int nextAge = curAge + 1;
            if (curAge >= life) {
                expired++;
                continue;
            }

            byte k = lk[read];
            int fl = lf[read];
            boolean hasPhys = (fl & 1) != 0;
            boolean onGnd = (fl & 2) != 0;
            boolean stopped = (fl & 4) != 0;

            double vx = lxd[read];
            double vy = lyd[read] - 0.04 * (double) lgrav[read];
            double vz = lzd[read];

            double nMinX = bMinX[read], nMinY = bMinY[read], nMinZ = bMinZ[read];
            double nMaxX = bMaxX[read], nMaxY = bMaxY[read], nMaxZ = bMaxZ[read];
            double nx = curX, ny = curY, nz = curZ;

            if (!stopped) {
                double origX = vx, origY = vy, origZ = vz;
                double dx = vx, dy = vy, dz = vz;
                if (hasPhys && (dx != 0.0 || dy != 0.0 || dz != 0.0)
                    && (dx * dx + dy * dy + dz * dz < MAX_COLLISION_VEL_SQ)) {
                    if (level != null && !isSweptBoxAllAir(level, PackedCombatParticles::airSections,
                            nMinX, nMinY, nMinZ, nMaxX, nMaxY, nMaxZ, dx, dy, dz)) {
                        Vec3 res = Entity.collideBoundingBox(
                            CollisionContext.positionContext(curY),
                            new Vec3(dx, dy, dz),
                            new AABB(nMinX, nMinY, nMinZ, nMaxX, nMaxY, nMaxZ),
                            level, List.of());
                        dx = res.x;
                        dy = res.y;
                        dz = res.z;
                        collidedMoves++;
                    } else {
                        airFastMoves++;
                    }
                }
                if (dx != 0.0 || dy != 0.0 || dz != 0.0) {
                    nMinX += dx; nMinY += dy; nMinZ += dz;
                    nMaxX += dx; nMaxY += dy; nMaxZ += dz;
                    nx = (nMinX + nMaxX) / 2.0;
                    ny = nMinY;
                    nz = (nMinZ + nMaxZ) / 2.0;
                }
                if (Math.abs(origY) >= STOP_EPSILON && Math.abs(dy) < STOP_EPSILON) {
                    stopped = true;
                }
                onGnd = origY != dy && origY < 0.0;
                if (origX != dx) vx = 0.0;
                if (origZ != dz) vz = 0.0;
            }

            double fr = (double) lfric[read];
            vx *= fr;
            vy *= fr;
            vz *= fr;
            if (onGnd) {
                vx *= 0.7;
                vz *= 0.7;
            }

            float r = lr[read], g = lg[read], b = lb[read], a = la[read];
            TextureAtlasSprite sprite = lspr[read];
            SpriteSet set = lsets[read];
            if (k == KIND_CRIT) {
                g *= 0.96F;
                b *= 0.9F;
            } else if (k == KIND_TOTEM) {
                if (set != null) sprite = set.get(nextAge, life);
                if (nextAge > life / 2) {
                    a = 1.0F - ((float) nextAge - (float) (life / 2)) / (float) life;
                }
            } else if (k == KIND_EXPLODE) {
                if (set != null) sprite = set.get(nextAge, life);
            }

            lk[write] = k;
            lf[write] = (byte) ((hasPhys ? 1 : 0) | (onGnd ? 2 : 0) | (stopped ? 4 : 0));
            lxo[write] = curX; lyo[write] = curY; lzo[write] = curZ;
            lx[write] = nx; ly[write] = ny; lz[write] = nz;
            bMinX[write] = nMinX; bMinY[write] = nMinY; bMinZ[write] = nMinZ;
            bMaxX[write] = nMaxX; bMaxY[write] = nMaxY; bMaxZ[write] = nMaxZ;
            lxd[write] = vx; lyd[write] = vy; lzd[write] = vz;
            lgrav[write] = lgrav[read]; lfric[write] = lfric[read]; lsz[write] = lsz[read];
            lr[write] = r; lg[write] = g; lb[write] = b; la[write] = a;
            lage[write] = nextAge; llife[write] = life;
            lspr[write] = sprite;
            lsets[write] = set;
            if (k == KIND_TOTEM) newTranslucent++;
            else newOpaque++;
            write++;
        }

        if (write < n) {
            Arrays.fill(lspr, write, n, null);
            Arrays.fill(lsets, write, n, null);
        }
        count = write;
        opaqueCount = newOpaque;
        translucentCount = newTranslucent;
    }

    @FunctionalInterface
    interface SectionCheck<T> {
        boolean allAir(T level, int chunkX, int chunkZ, int minSectionY, int maxSectionY);
    }

    /** Only check a single loaded column. Leave every cross-column query to the normal solver. */
    static <T> boolean isSweptBoxAllAir(
        T level, SectionCheck<T> sections,
        double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
        double dx, double dy, double dz
    ) {
        double sMinX = dx < 0.0 ? minX + dx : minX;
        double sMaxX = dx > 0.0 ? maxX + dx : maxX;
        double sMinY = dy < 0.0 ? minY + dy : minY;
        double sMaxY = dy > 0.0 ? maxY + dy : maxY;
        double sMinZ = dz < 0.0 ? minZ + dz : minZ;
        double sMaxZ = dz > 0.0 ? maxZ + dz : maxZ;

        // BlockCollisions visits the adjacent blocks too. A fence below the section can reach into it.
        // Reject non-finite or out-of-range coordinates before adding the inclusive cursor padding.
        if (!(sMinX > Integer.MIN_VALUE + 1 && sMaxX < Integer.MAX_VALUE - 1
                && sMinY > Integer.MIN_VALUE + 1 && sMaxY < Integer.MAX_VALUE - 1
                && sMinZ > Integer.MIN_VALUE + 1 && sMaxZ < Integer.MAX_VALUE - 1)) return false;
        int secMinX = (Mth.floor(sMinX - 1.0E-7) - 1) >> 4;
        int secMaxX = (Mth.floor(sMaxX + 1.0E-7) + 1) >> 4;
        int secMinY = (Mth.floor(sMinY - 1.0E-7) - 1) >> 4;
        int secMaxY = (Mth.floor(sMaxY + 1.0E-7) + 1) >> 4;
        int secMinZ = (Mth.floor(sMinZ - 1.0E-7) - 1) >> 4;
        int secMaxZ = (Mth.floor(sMaxZ + 1.0E-7) + 1) >> 4;

        if (secMinX != secMaxX || secMinZ != secMaxZ) return false;
        return sections.allAir(level, secMinX, secMinZ, secMinY, secMaxY);
    }

    private static boolean airSections(ClientLevel level, int chunkX, int chunkZ, int secMinY, int secMaxY) {
        int levelMinSec = level.getMinSectionY();
        int levelMaxSec = level.getMaxSectionY();
        if (secMinY < levelMinSec || secMaxY > levelMaxSec) return false;

        LevelChunk chunk = level.getChunkSource().getChunkNow(chunkX, chunkZ);
        if (chunk == null) return false;
        LevelChunkSection[] sections = chunk.getSections();
        for (int sy = secMinY; sy <= secMaxY; sy++) {
            int idx = sy - levelMinSec;
            if (idx < 0 || idx >= sections.length || !sections[idx].hasOnlyAir()) {
                return false;
            }
        }
        return true;
    }

    /** Extracts packed particles into {@link QuadParticleRenderState} (standard path or GPU fallback drain). */
    public void extract(QuadParticleRenderState state, ClientLevel level, Frustum frustum, Camera camera,
                        float partialTick, boolean wantOpaque, boolean wantTranslucent) {
        int n = count;
        if (n == 0 || level == null) return;
        if (!wantOpaque && !wantTranslucent) return;
        if (wantOpaque && !wantTranslucent && opaqueCount == 0) return;
        if (!wantOpaque && wantTranslucent && translucentCount == 0) return;

        SingleQuadParticle.FacingCameraMode.LOOKAT_XYZ.setRotation(scratchRot, camera, partialTick);
        float qx = scratchRot.x, qy = scratchRot.y, qz = scratchRot.z, qw = scratchRot.w;
        var camPos = camera.position();
        double camX = camPos.x(), camY = camPos.y(), camZ = camPos.z();
        double pt = partialTick;
        boolean useLightCache = ParticleLightCache.active(level);
        BlockPos.MutableBlockPos pos = scratchPos;
        Method markSprite = SODIUM_MARK_SPRITE_ACTIVE;

        for (int i = 0; i < n; i++) {
            byte k = kind[i];
            boolean isTrans = (k == KIND_TOTEM);
            if (isTrans ? !wantTranslucent : !wantOpaque) continue;

            double px = x[i], py = y[i], pz = z[i];
            if (!frustum.pointInFrustum(px, py, pz)) continue;
            TextureAtlasSprite sprite = sprites[i];
            if (sprite == null) continue;
            if (markSprite != null) {
                try { markSprite.invoke(null, sprite); } catch (Throwable ignored) {}
            }
            float rx = (float) (Mth.lerp(pt, xo[i], px) - camX);
            float ry = (float) (Mth.lerp(pt, yo[i], py) - camY);
            float rz = (float) (Mth.lerp(pt, zo[i], pz) - camZ);
            float size = k == KIND_CRIT
                ? quadSize[i] * Mth.clamp(((float) age[i] + partialTick) / (float) lifetime[i] * 32.0F, 0.0F, 1.0F)
                : quadSize[i];
            int color = ARGB.colorFromFloat(alpha[i], rCol[i], gCol[i], bCol[i]);
            int light = isTrans ? FULL_BRIGHT : sampleWorldLight(level, pos, px, py, pz, useLightCache);
            state.add(isTrans ? SingleQuadParticle.Layer.TRANSLUCENT : SingleQuadParticle.Layer.OPAQUE,
                rx, ry, rz, qx, qy, qz, qw, size,
                sprite.getU0(), sprite.getU1(), sprite.getV0(), sprite.getV1(), color, light);
        }
    }

    /**
     * Zero-copy direct stream from SoA columns straight into {@code GpuInstancedParticleRenderer}'s 56 B/instance
     * staging buffer, eliminating all intermediate {@link QuadParticleRenderState} array allocations and copies.
     *
     * @return number of visible particles written to {@code dst} starting at {@code offsetBytes}
     */
    public int streamDirectToGpu(ByteBuffer dst, int offsetBytes, int maxWrite,
                                 ClientLevel level, Frustum frustum, Camera camera,
                                 float partialTick, boolean translucentLayer) {
        int n = count;
        if (n == 0 || level == null || maxWrite <= 0) return 0;
        if (translucentLayer ? translucentCount == 0 : opaqueCount == 0) return 0;

        SingleQuadParticle.FacingCameraMode.LOOKAT_XYZ.setRotation(scratchRot, camera, partialTick);
        float qx = scratchRot.x, qy = scratchRot.y, qz = scratchRot.z, qw = scratchRot.w;
        var camPos = camera.position();
        double camX = camPos.x(), camY = camPos.y(), camZ = camPos.z();
        double pt = partialTick;
        boolean useLightCache = ParticleLightCache.active(level);
        BlockPos.MutableBlockPos pos = scratchPos;
        Method markSprite = SODIUM_MARK_SPRITE_ACTIVE;

        int written = 0;
        int off = offsetBytes;
        for (int i = 0; i < n && written < maxWrite; i++) {
            byte k = kind[i];
            boolean isTrans = (k == KIND_TOTEM);
            if (isTrans != translucentLayer) continue;

            double px = x[i], py = y[i], pz = z[i];
            if (!frustum.pointInFrustum(px, py, pz)) continue;
            TextureAtlasSprite sprite = sprites[i];
            if (sprite == null) continue;
            if (markSprite != null) {
                try { markSprite.invoke(null, sprite); } catch (Throwable ignored) {}
            }

            float rx = (float) (Mth.lerp(pt, xo[i], px) - camX);
            float ry = (float) (Mth.lerp(pt, yo[i], py) - camY);
            float rz = (float) (Mth.lerp(pt, zo[i], pz) - camZ);
            float size = k == KIND_CRIT
                ? quadSize[i] * Mth.clamp(((float) age[i] + partialTick) / (float) lifetime[i] * 32.0F, 0.0F, 1.0F)
                : quadSize[i];
            int abgr = GpuInstancedItemRenderer.argbToAbgr(ARGB.colorFromFloat(alpha[i], rCol[i], gCol[i], bCol[i]));
            int light = isTrans ? FULL_BRIGHT : sampleWorldLight(level, pos, px, py, pz, useLightCache);

            dst.putFloat(off, rx);
            dst.putFloat(off + 4, ry);
            dst.putFloat(off + 8, rz);
            dst.putFloat(off + 12, qx);
            dst.putFloat(off + 16, qy);
            dst.putFloat(off + 20, qz);
            dst.putFloat(off + 24, qw);
            dst.putFloat(off + 28, size);
            dst.putFloat(off + 32, sprite.getU0());
            dst.putFloat(off + 36, sprite.getU1());
            dst.putFloat(off + 40, sprite.getV0());
            dst.putFloat(off + 44, sprite.getV1());
            dst.putInt(off + 48, abgr);
            dst.putInt(off + 52, light);
            off += InstancedParticlePipeline.INSTANCE_STRIDE;
            written++;
        }
        directGpuStreamed += written;
        return written;
    }

    private static int sampleWorldLight(ClientLevel level, BlockPos.MutableBlockPos pos,
                                        double px, double py, double pz, boolean useLightCache) {
        pos.set(Mth.floor(px), Mth.floor(py), Mth.floor(pz));
        if (!level.hasChunkAt(pos)) return 0;
        if (useLightCache) {
            long key = pos.asLong();
            int cached = ParticleLightCache.find(key);
            if (cached >= 0) return cached;
            int light = LightCoordsUtil.getLightCoords(level, pos);
            ParticleLightCache.store(key, light);
            return light;
        }
        return LightCoordsUtil.getLightCoords(level, pos);
    }

    public int size() { return count; }
    public boolean isEmpty() { return count == 0; }
    public int opaqueCount() { return opaqueCount; }
    public int translucentCount() { return translucentCount; }

    public void clear() {
        if (count > 0) {
            Arrays.fill(sprites, 0, count, null);
            Arrays.fill(spriteSets, 0, count, null);
            count = opaqueCount = translucentCount = 0;
        }
    }

    // Read-only test accessors
    public double x(int i) { return x[i]; }
    public double y(int i) { return y[i]; }
    public double z(int i) { return z[i]; }
    public double xd(int i) { return xd[i]; }
    public double yd(int i) { return yd[i]; }
    public double zd(int i) { return zd[i]; }
    public float rCol(int i) { return rCol[i]; }
    public float gCol(int i) { return gCol[i]; }
    public float bCol(int i) { return bCol[i]; }
    public float alpha(int i) { return alpha[i]; }
    public int age(int i) { return age[i]; }
    public int lifetime(int i) { return lifetime[i]; }

    public String summary() {
        return String.format(Locale.ROOT,
            "PackedCombatParticles: live=%d (opaque=%d trans=%d) peak=%d crit=%d totem=%d explode=%d "
                + "expired=%d air_fast=%d collided=%d direct_gpu=%d",
            count, opaqueCount, translucentCount, peakCount,
            admittedCrit, admittedTotem, admittedExplode,
            expired, airFastMoves, collidedMoves, directGpuStreamed);
    }
}
