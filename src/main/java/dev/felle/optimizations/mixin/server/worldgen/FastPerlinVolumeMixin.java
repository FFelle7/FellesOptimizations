package dev.felle.optimizations.mixin.server.worldgen;

import dev.felle.optimizations.sim.worldgen.WorldgenOptimizations;
import net.minecraft.util.Mth;
import net.minecraft.world.level.levelgen.densityfunction.DensityBuffer;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.synth.GradientNoise;
import net.minecraft.world.level.levelgen.synth.PerlinNoise;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * WG-12: Fused, zero-allocation {@link PerlinNoise#addToVolume} kernel.
 *
 * <p>JFR profiling of Cycle 7 worldgen identified {@code GradientNoise.permute} (8.77%) +
 * {@code PerlinNoise.addToVolume} (2.53%) = 11.30% of Worker-Main CPU. Vanilla recomputes
 * {@code wrap(blockY * yScale) + offsetY}, {@code Mth.floor}, {@code dy}, and {@code smoothstep(dy)}
 * {@code sizeX * sizeZ} times per volume (25x for a 5x5x49 cell volume) and {@code blockX} coordinates
 * {@code sizeZ} times, while performing 12 virtual {@code permute}/{@code permuteToGrad} calls and
 * {@code Gradient} object dereferences per Y-cell transition.
 *
 * <p>This kernel precomputes X and Y axis tables once per volume in thread-local scratch buffers,
 * hoists {@code byte[] perms} into a local variable, replaces {@code Gradient} object loads with
 * primitive {@code GX/GY/GZ} tables matching {@code GradientNoise.GRADIENT} identically, and writes
 * directly into {@code DensityBuffer}'s backing {@code float[]}, preserving bit-exact IEEE-754 output.
 */
@Mixin(PerlinNoise.class)
public abstract class FastPerlinVolumeMixin extends GradientNoise {
    protected FastPerlinVolumeMixin(net.minecraft.util.RandomSource random) {
        super(random);
    }

    @Unique
    private static final float[] FELLESOPT_GX = {
        1f, -1f, 1f, -1f, 1f, -1f, 1f, -1f,
        0f, 0f, 0f, 0f, 1f, 0f, -1f, 0f
    };
    @Unique
    private static final float[] FELLESOPT_GY = {
        1f, 1f, -1f, -1f, 0f, 0f, 0f, 0f,
        1f, -1f, 1f, -1f, 1f, -1f, 1f, -1f
    };
    @Unique
    private static final float[] FELLESOPT_GZ = {
        0f, 0f, 0f, 0f, 1f, 1f, -1f, -1f,
        1f, 1f, -1f, -1f, 0f, 1f, 0f, -1f
    };

    @Unique
    private static final class AxisScratch {
        int[] yi = new int[128];
        float[] yf = new float[128];
        float[] fy = new float[128];
        float[] xf = new float[32];
        float[] fx = new float[32];
        int[] px0 = new int[32];
        int[] px1 = new int[32];

        void ensureY(int n) {
            if (yi.length < n) {
                int cap = Math.max(n, yi.length * 2);
                yi = new int[cap];
                yf = new float[cap];
                fy = new float[cap];
            }
        }

        void ensureX(int n) {
            if (xf.length < n) {
                int cap = Math.max(n, xf.length * 2);
                xf = new float[cap];
                fx = new float[cap];
                px0 = new int[cap];
                px1 = new int[cap];
            }
        }
    }

    @Unique
    private static final ThreadLocal<AxisScratch> FELLESOPT_SCRATCH = ThreadLocal.withInitial(AxisScratch::new);

    @Inject(method = "addToVolume", at = @At("HEAD"), cancellable = true)
    private void fellesopt$fastAddToVolume(
        DensityBuffer buffer, DensityVolume volume, double xzScale, double yScale, float amplitude, CallbackInfo ci
    ) {
        if (!WorldgenOptimizations.isRuntimeEnabled()) {
            return;
        }
        int sizeZ = volume.sizeZ();
        int sizeX = volume.sizeX();
        int sizeY = volume.sizeY();
        if (sizeZ <= 0 || sizeX <= 0 || sizeY <= 0) {
            ci.cancel();
            return;
        }

        byte[] p = this.perms;
        float[] out = ((DensityBufferAccessor) (Object) buffer).fellesopt$values();
        if (out == null || out.length < sizeZ * sizeX * sizeY) {
            return;
        }

        AxisScratch sc = FELLESOPT_SCRATCH.get();
        sc.ensureY(sizeY);
        sc.ensureX(sizeX);

        int[] yiArr = sc.yi;
        float[] yfArr = sc.yf;
        float[] fyArr = sc.fy;
        double oy = this.offsetY;
        for (int y = 0; y < sizeY; y++) {
            double wy = GradientNoise.wrap((double) volume.blockY(y) * yScale) + oy;
            int iy = Mth.floor(wy);
            float dy = (float) (wy - (double) iy);
            yiArr[y] = iy;
            yfArr[y] = dy;
            fyArr[y] = Mth.smoothstep(dy);
        }

        float[] xfArr = sc.xf;
        float[] fxArr = sc.fx;
        int[] px0Arr = sc.px0;
        int[] px1Arr = sc.px1;
        double ox = this.offsetX;
        for (int x = 0; x < sizeX; x++) {
            double wx = GradientNoise.wrap((double) volume.blockX(x) * xzScale) + ox;
            int ix = Mth.floor(wx);
            float dx = (float) (wx - (double) ix);
            xfArr[x] = dx;
            fxArr[x] = Mth.smoothstep(dx);
            px0Arr[x] = p[ix & 255] & 255;
            px1Arr[x] = p[(ix + 1) & 255] & 255;
        }

        float[] gx = FELLESOPT_GX;
        float[] gy = FELLESOPT_GY;
        float[] gz = FELLESOPT_GZ;
        double oz = this.offsetZ;
        int outIdx = 0;

        float d000 = 0f, d100 = 0f, d010 = 0f, d110 = 0f;
        float d001 = 0f, d101 = 0f, d011 = 0f, d111 = 0f;
        float y000 = 0f, y100 = 0f, y010 = 0f, y110 = 0f;
        float y001 = 0f, y101 = 0f, y011 = 0f, y111 = 0f;

        for (int z = 0; z < sizeZ; z++) {
            double wz = GradientNoise.wrap((double) volume.blockZ(z) * xzScale) + oz;
            int iz = Mth.floor(wz);
            float dz = (float) (wz - (double) iz);
            float dz1 = dz - 1.0f;
            float fz = Mth.smoothstep(dz);

            for (int x = 0; x < sizeX; x++) {
                float dx = xfArr[x];
                float dx1 = dx - 1.0f;
                float fx = fxArr[x];
                int px0 = px0Arr[x];
                int px1 = px1Arr[x];
                int lastYi = Integer.MIN_VALUE;

                for (int y = 0; y < sizeY; y++) {
                    int iy = yiArr[y];
                    float dy = yfArr[y];
                    float fy = fyArr[y];

                    if (iy != lastYi) {
                        int p00 = p[(px0 + iy) & 255] & 255;
                        int p01 = p[(px0 + iy + 1) & 255] & 255;
                        int p10 = p[(px1 + iy) & 255] & 255;
                        int p11 = p[(px1 + iy + 1) & 255] & 255;

                        int g000 = p[(p00 + iz) & 255] & 15;
                        d000 = gx[g000] * dx + gz[g000] * dz;
                        y000 = gy[g000];

                        int g100 = p[(p10 + iz) & 255] & 15;
                        d100 = gx[g100] * dx1 + gz[g100] * dz;
                        y100 = gy[g100];

                        int g010 = p[(p01 + iz) & 255] & 15;
                        d010 = gx[g010] * dx + gz[g010] * dz;
                        y010 = gy[g010];

                        int g110 = p[(p11 + iz) & 255] & 15;
                        d110 = gx[g110] * dx1 + gz[g110] * dz;
                        y110 = gy[g110];

                        int iz1 = iz + 1;
                        int g001 = p[(p00 + iz1) & 255] & 15;
                        d001 = gx[g001] * dx + gz[g001] * dz1;
                        y001 = gy[g001];

                        int g101 = p[(p10 + iz1) & 255] & 15;
                        d101 = gx[g101] * dx1 + gz[g101] * dz1;
                        y101 = gy[g101];

                        int g011 = p[(p01 + iz1) & 255] & 15;
                        d011 = gx[g011] * dx + gz[g011] * dz1;
                        y011 = gy[g011];

                        int g111 = p[(p11 + iz1) & 255] & 15;
                        d111 = gx[g111] * dx1 + gz[g111] * dz1;
                        y111 = gy[g111];

                        lastYi = iy;
                    }

                    float dy1 = dy - 1.0f;
                    float val = Mth.lerp3(
                        fx, fy, fz,
                        d000 + y000 * dy,
                        d100 + y100 * dy,
                        d010 + y010 * dy1,
                        d110 + y110 * dy1,
                        d001 + y001 * dy,
                        d101 + y101 * dy,
                        d011 + y011 * dy1,
                        d111 + y111 * dy1
                    );
                    out[outIdx++] += amplitude * val;
                }
            }
        }
        ci.cancel();
    }
}
