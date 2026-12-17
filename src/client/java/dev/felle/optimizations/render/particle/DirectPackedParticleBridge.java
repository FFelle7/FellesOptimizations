package dev.felle.optimizations.render.particle;

import java.nio.ByteBuffer;
import java.util.IdentityHashMap;
import net.minecraft.client.Camera;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.state.level.QuadParticleRenderState;

/**
 * Zero-copy bridge from packed SoA particle lanes ({@link PackedTownParticles}, {@link PackedCombatParticles})
 * directly into {@link dev.felle.optimizations.render.gpu.GpuInstancedParticleRenderer} (P1+P2 integration).
 *
 * <p>Render-thread only. Avoids allocating or copying intermediate {@link QuadParticleRenderState} float/int storage
 * arrays when GPU instanced particles are active, while automatically draining into {@link QuadParticleRenderState}
 * whenever GPU instancing falls back to vanilla.
 */
public final class DirectPackedParticleBridge {
    public static final class PendingSource {
        public final PackedTownParticles town;
        public final PackedCombatParticles combat;
        public final ClientLevel level;
        public final Frustum frustum;
        public final Camera camera;
        public final float partialTick;
        public boolean opaqueConsumed;
        public boolean translucentConsumed;

        PendingSource(PackedTownParticles town, PackedCombatParticles combat,
                      ClientLevel level, Frustum frustum, Camera camera, float partialTick) {
            this.town = town;
            this.combat = combat;
            this.level = level;
            this.frustum = frustum;
            this.camera = camera;
            this.partialTick = partialTick;
        }

        public int maxCountFor(boolean translucent) {
            if (translucent) {
                return translucentConsumed || combat == null ? 0 : combat.translucentCount();
            }
            if (opaqueConsumed) return 0;
            int n = town != null ? town.size() : 0;
            if (combat != null) n += combat.opaqueCount();
            return n;
        }

        public int streamToGpu(ByteBuffer dst, int offsetBytes, int maxWrite, boolean translucent) {
            int written = 0;
            if (!translucent) {
                if (opaqueConsumed) return 0;
                opaqueConsumed = true;
                if (town != null && !town.isEmpty()) {
                    written += town.streamDirectToGpu(dst, offsetBytes, maxWrite, level, frustum, camera, partialTick);
                }
                if (combat != null && combat.opaqueCount() > 0 && written < maxWrite) {
                    written += combat.streamDirectToGpu(dst, offsetBytes + written * 56, maxWrite - written,
                        level, frustum, camera, partialTick, false);
                }
            } else {
                if (translucentConsumed) return 0;
                translucentConsumed = true;
                if (combat != null && combat.translucentCount() > 0) {
                    written += combat.streamDirectToGpu(dst, offsetBytes, maxWrite, level, frustum, camera, partialTick, true);
                }
            }
            return written;
        }

        public void drainToRenderState(QuadParticleRenderState state, boolean wantOpaque, boolean wantTranslucent) {
            if (wantOpaque && !opaqueConsumed) {
                opaqueConsumed = true;
                if (town != null && !town.isEmpty()) {
                    town.extract(state, level, frustum, camera, partialTick);
                }
                if (combat != null && combat.opaqueCount() > 0) {
                    combat.extract(state, level, frustum, camera, partialTick, true, false);
                }
            }
            if (wantTranslucent && !translucentConsumed) {
                translucentConsumed = true;
                if (combat != null && combat.translucentCount() > 0) {
                    combat.extract(state, level, frustum, camera, partialTick, false, true);
                }
            }
        }
    }

    private static final IdentityHashMap<QuadParticleRenderState, PendingSource> PENDING = new IdentityHashMap<>();
    private static long directFrames;
    private static long directParticles;
    private static long fallbackDrains;

    /** Lifetime admission counters for packed lanes (client thread, diagnostics only). */
    public static long admittedTown, admittedCrit, admittedTotem, admittedExplode;

    private DirectPackedParticleBridge() {}

    private static final boolean SKIP_EMPTY_CLEAR = Boolean.getBoolean("fellesopt.idlePoll");

    public static void clearFrame() {
        if (!SKIP_EMPTY_CLEAR || !PENDING.isEmpty()) PENDING.clear();
    }

    public static void register(QuadParticleRenderState state, PackedTownParticles town, PackedCombatParticles combat,
                                ClientLevel level, Frustum frustum, Camera camera, float partialTick) {
        PENDING.put(state, new PendingSource(town, combat, level, frustum, camera, partialTick));
    }

    public static PendingSource get(QuadParticleRenderState state) {
        return PENDING.get(state);
    }

    public static boolean hasPending(QuadParticleRenderState state) {
        PendingSource src = PENDING.get(state);
        return src != null && (src.maxCountFor(false) > 0 || src.maxCountFor(true) > 0);
    }

    public static void drainIfPending(QuadParticleRenderState state, boolean wantOpaque, boolean wantTranslucent) {
        PendingSource src = PENDING.get(state);
        if (src == null) return;
        boolean hadWork = (wantOpaque && !src.opaqueConsumed && src.maxCountFor(false) > 0)
            || (wantTranslucent && !src.translucentConsumed && src.maxCountFor(true) > 0);
        if (hadWork) {
            src.drainToRenderState(state, wantOpaque, wantTranslucent);
            fallbackDrains++;
        }
        if (src.opaqueConsumed && src.translucentConsumed) {
            PENDING.remove(state);
        }
    }

    public static void recordDirectStream(int count) {
        if (count > 0) {
            directFrames++;
            directParticles += count;
        }
    }

    public static long directParticles() { return directParticles; }
    public static long fallbackDrains() { return fallbackDrains; }
}
