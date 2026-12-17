package dev.felle.optimizations.render.gpu;

import java.lang.reflect.Field;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.ByteBuffer;
import net.caffeinemc.mods.sodium.api.texture.SpriteUtil;
import net.caffeinemc.mods.sodium.client.model.quad.BakedQuadView;
import net.caffeinemc.mods.sodium.client.render.immediate.model.ModelCuboid;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import org.joml.Vector3fc;

/**
 * Isolated optional Sodium bridge for GPU-resident item rendering.
 *
 * <p>Never loaded unless Sodium is present, keeping Sodium strictly optional on standalone Fabric.
 */
public final class SodiumGpuCompat {
    private static final boolean PRESENT = FabricLoader.getInstance().isModLoaded("sodium");

    private SodiumGpuCompat() {}

    public static boolean sodiumPresent() {
        return PRESENT;
    }

    /**
     * Returns the packed RGBA8_SNORM local quad normal matching the active CPU emitter:
     * Sodium's {@code BakedQuadView.getFaceNormal()} when Sodium is installed, or vanilla's
     * {@code quad.direction().getUnitVec3f()} otherwise.
     */
    public static int packedLocalNormal(BakedQuad quad) {
        if (PRESENT) {
            return SodiumBridge.faceNormal(quad);
        }
        return packNormal(quad.direction().getUnitVec3f());
    }

    public static void markSpriteActive(TextureAtlasSprite sprite) {
        if (PRESENT && sprite != null) {
            SodiumBridge.markActive(sprite);
        }
    }

    /**
     * Counts drawable faces in Sodium's {@code ModelCuboid} attached to {@code cube}, or returns {@code -1} if Sodium
     * is absent or its cuboid field is unavailable.
     */
    public static int sodiumCuboidQuadCount(ModelPart.Cube cube) {
        if (!PRESENT || cube == null) return -1;
        return SodiumBridge.cuboidQuadCount(cube);
    }

    /**
     * Emits Sodium's exact {@code ModelCuboid} faces (36 B/vertex: {@code CubeOrigin, CubeDelta, UV0, LocalNormal})
     * matching Sodium's {@code EntityRenderer.prepareVertices}, {@code positions}, {@code textures}, and {@code normals}.
     * Returns {@code true} if emitted via Sodium's cuboid, or {@code false} to use vanilla {@link ModelPart.Cube}.
     */
    public static boolean emitSodiumCuboidVertices(ModelPart.Cube cube, ByteBuffer dst) {
        if (!PRESENT || cube == null) return false;
        return SodiumBridge.emitCuboidVertices(cube, dst);
    }

    public static int packNormal(Vector3fc n) {
        int x = ((int) (Mth.clamp(n.x(), -1.0f, 1.0f) * 127.0f)) & 0xFF;
        int y = ((int) (Mth.clamp(n.y(), -1.0f, 1.0f) * 127.0f)) & 0xFF;
        int z = ((int) (Mth.clamp(n.z(), -1.0f, 1.0f) * 127.0f)) & 0xFF;
        return x | (y << 8) | (z << 16);
    }

    static boolean supportsItemNormals() {
        return !PRESENT || SodiumBridge.NORMAL != null;
    }

    private static final class SodiumBridge {
        private static final MethodHandle NORMAL = resolveNormal();

        private static MethodHandle resolveNormal() {
            for (String name : new String[] {"sodium$getFaceNormal", "getFaceNormal"}) {
                try {
                    return MethodHandles.publicLookup().findVirtual(BakedQuadView.class, name, MethodType.methodType(int.class));
                } catch (ReflectiveOperationException | LinkageError missing) {
                    // Sodium 0.9.4 namespaced this method. Both known versions return a packed int.
                }
            }
            return null;
        }

        private static final Field CUBOID_FIELD = resolveCuboidField();
        private static final int[] PACKED_DIRECTION_NORMALS = {
            packNormal(Direction.DOWN.getUnitVec3f()),  // 0: FACE_NEG_Y
            packNormal(Direction.UP.getUnitVec3f()),    // 1: FACE_POS_Y
            packNormal(Direction.EAST.getUnitVec3f()),  // 2: FACE_POS_X
            packNormal(Direction.NORTH.getUnitVec3f()), // 3: FACE_NEG_Z
            packNormal(Direction.WEST.getUnitVec3f()),  // 4: FACE_NEG_X
            packNormal(Direction.SOUTH.getUnitVec3f())  // 5: FACE_POS_Z
        };

        private static Field resolveCuboidField() {
            try {
                Field f = ModelPart.Cube.class.getDeclaredField("sodium$cuboid");
                f.setAccessible(true);
                return f;
            } catch (Throwable t) {
                return null;
            }
        }

        private static ModelCuboid getCuboid(ModelPart.Cube cube) {
            if (CUBOID_FIELD == null) return null;
            try {
                return (ModelCuboid) CUBOID_FIELD.get(cube);
            } catch (Throwable t) {
                return null;
            }
        }

        static int cuboidQuadCount(ModelPart.Cube cube) {
            ModelCuboid c = getCuboid(cube);
            if (c == null) return -1;
            int count = 0;
            for (int f = 0; f < ModelCuboid.NUM_CUBE_FACES; f++) {
                if (c.shouldDrawFace(f)) count++;
            }
            return count;
        }

        static boolean emitCuboidVertices(ModelPart.Cube cube, ByteBuffer dst) {
            ModelCuboid c = getCuboid(cube);
            if (c == null) return false;
            float ox = c.originX, oy = c.originY, oz = c.originZ;
            float sx = c.sizeX, sy = c.sizeY, sz = c.sizeZ;
            int[] positions = c.positions;
            long[] textures = c.textures;
            int[] normals = c.normals;
            for (int f = 0; f < ModelCuboid.NUM_CUBE_FACES; f++) {
                if (!c.shouldDrawFace(f)) continue;
                int normalIdx = normals[f];
                int packedNormal = (normalIdx >= 0 && normalIdx < PACKED_DIRECTION_NORMALS.length)
                    ? PACKED_DIRECTION_NORMALS[normalIdx] : 0;
                int base = f * 4;
                for (int v = 0; v < 4; v++) {
                    int corner = positions[base + v];
                    // Exact mapping of ModelCuboid.VERTEX_* indices 0..7:
                    // 0:(0,0,0) 1:(1,0,0) 2:(1,1,0) 3:(0,1,0) 4:(0,0,1) 5:(1,0,1) 6:(1,1,1) 7:(0,1,1)
                    float dx = (corner == 1 || corner == 2 || corner == 5 || corner == 6) ? sx : 0f;
                    float dy = (corner == 2 || corner == 3 || corner == 6 || corner == 7) ? sy : 0f;
                    float dz = (corner >= 4) ? sz : 0f;
                    dst.putFloat(ox);
                    dst.putFloat(oy);
                    dst.putFloat(oz);
                    dst.putFloat(dx);
                    dst.putFloat(dy);
                    dst.putFloat(dz);
                    dst.putLong(textures[base + v]); // native-order (u, v) float bits via Int2.pack
                    dst.putInt(packedNormal);
                }
            }
            return true;
        }

        static int faceNormal(BakedQuad quad) {
            try {
                return (int) NORMAL.invokeExact((BakedQuadView) (Object) quad);
            } catch (VirtualMachineError fatal) {
                throw fatal;
            } catch (Throwable unavailable) {
                throw new UnsupportedOperationException("Sodium quad normal unavailable", unavailable);
            }
        }

        static void markActive(TextureAtlasSprite sprite) {
            SpriteUtil.INSTANCE.markSpriteActive(sprite);
        }
    }
}
