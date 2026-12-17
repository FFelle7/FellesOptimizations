package dev.felle.optimizations.render;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.felle.optimizations.core.Features;
import net.minecraft.client.model.geom.ModelPart;
import org.joml.Matrix3f;
import org.joml.Matrix4f;

/**
 * Per-cube decisions inside a model submission (see {@link ModelContext}). Render thread only.
 *
 * <p>Empty cubes: every texel all six faces sample is fully transparent and the pipeline discards transparent texels,
 * so the cube draws nothing; it is not built.
 *
 * <p>Back faces: the cube is a closed, non-flat box and every texel of all six faces is fully opaque, so wherever the
 * camera is, the faces pointing away from it lie behind the faces pointing towards it. A face is skipped only when the
 * camera (the pose origin in the world pass) is more than {@link #MARGIN} blocks behind its plane, which also covers
 * the small eye offset of view bobbing. The decision is handed to Sodium's cuboid writer as a face mask.
 *
 * <p>This is VISUAL, not SAFE: entity pipelines draw both sides, and along a silhouette edge vanilla's far face can win
 * the depth tie with the near face it shares the edge with. The smoke test measures that as single edge pixels.
 */
public final class CubeCulling {
    /** How far behind a face's plane the camera must be before that face is skipped, in blocks. */
    public static final float MARGIN = 0.25f;
    /** Cubes thinner than this (in model pixels) on any axis are never culled: their two sides overlap. */
    static final float MIN_THICKNESS = 0.01f;
    /** Sodium {@code ModelCuboid} face indices: NEG_Y, POS_Y, NEG_X, NEG_Z, POS_X, POS_Z. */
    static final int NEG_Y = 0, POS_Y = 1, NEG_X = 2, NEG_Z = 3, POS_X = 4, POS_Z = 5;
    public static final int ALL_FACES = 0b111111;

    /** Faces Sodium may draw for the cube being compiled right now; {@link #ALL_FACES} outside our wrapper. */
    public static int faceMask = ALL_FACES;
    public static long cubesSkipped, cubesCulled, facesCulled;

    private CubeCulling() {}

    // MixinExtras passes arguments as objects even when the mask permits every face.
    // Only immutable boxes are shared. Each operation still receives its own argument array.
    private static final class PackedArguments {
        static final Integer[] LIGHT = new Integer[256];
        static final Integer[] NORMAL = new Integer[16];
        static final Integer[] HURT = new Integer[16];

        static {
            for (int i = 0; i < 16; i++) {
                for (int sky = 0; sky < 16; sky++) {
                    LIGHT[(i << 4) | sky] = (i << 4) | (sky << 20);
                }
                NORMAL[i] = i | (10 << 16);
                HURT[i] = i | (3 << 16);
            }
        }
    }

    public static Integer boxedLight(int packed) {
        int index = (packed & 0xf0) | ((packed >>> 20) & 15);
        Integer candidate = PackedArguments.LIGHT[index];
        // Smooth light and custom writers can use bits outside the ordinary two nibbles.
        return candidate.intValue() == packed ? candidate : Integer.valueOf(packed);
    }

    public static Integer boxedOverlay(int packed) {
        Integer[] row = (packed >>> 16) == 3 ? PackedArguments.HURT : PackedArguments.NORMAL;
        Integer candidate = row[packed & 15];
        return candidate.intValue() == packed ? candidate : Integer.valueOf(packed);
    }

    public static boolean cullingActive() { return ModelContext.cullBackFaces; }

    /** True when the cube draws nothing and can be skipped. */
    public static boolean skipEmpty(ModelPart.Cube cube) {
        if (!ModelContext.skipEmpty) return false;
        try {
            if ((TextureOpacity.cubeFlags(ModelContext.map, cube) & TextureOpacity.TRANSPARENT) == 0) return false;
            cubesSkipped++;
            return true;
        } catch (Throwable t) {
            ModelContext.skipEmpty = false;
            Features.EMPTY_CUBE_SKIP.fail("empty cube", t);
            return false;
        }
    }

    /** Face mask for the cube about to be compiled with {@code pose}; {@link #ALL_FACES} when nothing may be skipped. */
    public static int visibleFaces(ModelPart.Cube cube, PoseStack.Pose pose) {
        if (!ModelContext.cullBackFaces) return ALL_FACES;
        try {
            if (cube.maxX - cube.minX < MIN_THICKNESS || cube.maxY - cube.minY < MIN_THICKNESS || cube.maxZ - cube.minZ < MIN_THICKNESS) return ALL_FACES;
            if ((TextureOpacity.cubeFlags(ModelContext.map, cube) & TextureOpacity.OPAQUE) == 0) return ALL_FACES;
            int mask = mask(pose.pose(), pose.normal(), cube.minX / 16f, cube.minY / 16f, cube.minZ / 16f,
                cube.maxX / 16f, cube.maxY / 16f, cube.maxZ / 16f);
            if (mask != ALL_FACES) {
                cubesCulled++;
                facesCulled += 6 - Integer.bitCount(mask);
            }
            return mask;
        } catch (Throwable t) {
            ModelContext.cullBackFaces = false;
            Features.MODEL_BACKFACE_CULLING.fail("back faces", t);
            return ALL_FACES;
        }
    }

    /** Pure geometry, shared with the tests: which faces of the box have the origin in front of (or near) them. */
    public static int mask(Matrix4f pose, Matrix3f normal, float x0, float y0, float z0, float x1, float y1, float z1) {
        int mask = 0;
        if (keep(pose, normal, 0, -1, 0, x0, y0, z0)) mask |= 1 << NEG_Y;
        if (keep(pose, normal, 0, 1, 0, x0, y1, z0)) mask |= 1 << POS_Y;
        if (keep(pose, normal, -1, 0, 0, x0, y0, z0)) mask |= 1 << NEG_X;
        if (keep(pose, normal, 0, 0, -1, x0, y0, z0)) mask |= 1 << NEG_Z;
        if (keep(pose, normal, 1, 0, 0, x1, y0, z0)) mask |= 1 << POS_X;
        if (keep(pose, normal, 0, 0, 1, x0, y0, z1)) mask |= 1 << POS_Z;
        // A box needs at least one face towards any eye position; if the math says otherwise, keep everything.
        return mask == 0 ? ALL_FACES : mask;
    }

    /** False only when the origin is clearly behind the face's plane (the face points away from the camera). */
    private static boolean keep(Matrix4f pose, Matrix3f normal, float nx, float ny, float nz, float px, float py, float pz) {
        float wx = normal.m00() * nx + normal.m10() * ny + normal.m20() * nz;
        float wy = normal.m01() * nx + normal.m11() * ny + normal.m21() * nz;
        float wz = normal.m02() * nx + normal.m12() * ny + normal.m22() * nz;
        float length = (float) Math.sqrt(wx * wx + wy * wy + wz * wz);
        if (!(length > 1.0e-6f)) return true;
        float qx = pose.m00() * px + pose.m10() * py + pose.m20() * pz + pose.m30();
        float qy = pose.m01() * px + pose.m11() * py + pose.m21() * pz + pose.m31();
        float qz = pose.m02() * px + pose.m12() * py + pose.m22() * pz + pose.m32();
        // Signed distance of the origin behind the plane = dot(n, q) / |n|.
        return (wx * qx + wy * qy + wz * qz) / length <= MARGIN;
    }
}
