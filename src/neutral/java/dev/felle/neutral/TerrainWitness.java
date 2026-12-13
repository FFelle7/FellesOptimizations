package dev.felle.neutral;

import java.util.concurrent.atomic.AtomicBoolean;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.world.level.Level;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Local development worlds only. A capture proves content of a completed render target, never scanout. */
final class TerrainWitness {
    static final boolean ENABLED = Boolean.getBoolean("fellesopt.neutralTerrain");
    private static final Logger LOG = LoggerFactory.getLogger("FellesTerrainWitness");
    private static final AtomicBoolean pending = new AtomicBoolean();
    private static volatile Sample found;
    private static int trip;
    private static long installed;
    private static long arrived;
    private static long previousMiss;
    private static long neighbors, eligible;
    private static final boolean SECTIONS = Boolean.getBoolean("fellesopt.neutralSections");
    private static int reads;
    private static int chunk() { return trip == 2 ? 128 : 64; }

    private record Sample(long frame, long ready, int magenta, int lime, int w, int h) {}

    static void register() {
        net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents.CLIENT_STOPPING.register(
            client -> TerrainSubmission.close());
        ClientChunkEvents.CHUNK_LOAD.register((world, chunk) -> {
            if (SECTIONS && trip > 0 && trip <= 3 && world.dimension() == Level.OVERWORLD
                    && Math.abs(chunk.getPos().x() - chunk()) <= 1 && Math.abs(chunk.getPos().z() - 64) <= 1
                    && (chunk.getPos().x() != chunk() || chunk.getPos().z() != 64)) {
                LOG.info("WITNESS_HALO {} {} {} {} {}", trip, chunk.getPos().x(), chunk.getPos().z(),
                    System.currentTimeMillis(), System.nanoTime());
            }
            if (trip > 0 && trip <= 3 && world.dimension() == Level.OVERWORLD
                    && chunk.getPos().x() == chunk() && chunk.getPos().z() == 64 && installed == 0) {
                installed = System.nanoTime();
                LOG.info("WITNESS_INSTALL {} {}", trip, System.currentTimeMillis());
            }
        });
    }

    static void begin() {
        trip++;
        TerrainSubmission.arm(trip);
        installed = arrived = previousMiss = neighbors = eligible = 0;
        found = null;
        reads = 0;
        LOG.info("WITNESS_ARMED {}", trip);
    }

    static boolean tick(Minecraft client) {
        if (trip == 0 || trip > 3 || client.level == null || client.player == null
                || client.level.dimension() != Level.OVERWORLD) return false;
        if (!atTarget(client)) {
            if (arrived != 0) throw new IllegalStateException("Moved away from terrain target");
            return false;
        }
        if (arrived == 0) arrived = System.nanoTime();
        Sample sample = found;
        if (sample == null || pending.get()) return false;
        if (installed == 0 || sample.frame < installed) throw new IllegalStateException("Unanchored readback");
        LOG.info("WITNESS_PIXEL trip={} installedNs={} arrivalNs={} lastMissNs={} frameNs={} readyNs={} "
                + "reads={} magenta={} lime={} width={} height={}", trip, installed, arrived, previousMiss,
            sample.frame, sample.ready, reads, sample.magenta, sample.lime, sample.w, sample.h);
        if (trip == 3) {
            trip++;
            return true;
        }
        begin();
        return false;
    }

    private static boolean atTarget(Minecraft client) {
        return client.level != null && client.level.dimension() == Level.OVERWORLD && client.player != null
            && client.player.isSpectator() && Math.abs(client.player.getX() - (chunk() * 16 + 8)) < 0.1
            && Math.abs(client.player.getZ() - 1032) < 0.1 && Math.abs(client.player.getY() - 308) < 0.1
            && Math.abs(client.player.getXRot() - 90) < 0.1
            && Math.abs(net.minecraft.util.Mth.wrapDegrees(client.player.getYRot() - (trip == 2 ? 180 : 0))) < 0.1;
    }

    static void capture(Minecraft client) {
        if (SECTIONS && trip > 0 && trip <= 3 && installed != 0 && found == null && atTarget(client)) {
            if (!client.isSameThread()) throw new IllegalStateException("Client thread required");
            if (neighbors == 0) {
                boolean all = true;
                for (int x = chunk()-1; x <= chunk()+1; x++) for (int z = 63; z <= 65; z++)
                    all &= client.level.getChunkSource().hasChunk(x, z);
                if (all) {
                    neighbors = System.nanoTime();
                    LOG.info("WITNESS_NEIGHBORS {} {}", trip, neighbors);
                }
            }
            if (eligible == 0 && client.levelRenderer.isSectionCompiledAndVisible(
                    new net.minecraft.core.BlockPos(chunk()*16+8, 300, 1032),
                    net.minecraft.util.Util.toMillis(client.options.chunkSectionFadeInTime().get()))) {
                eligible = System.nanoTime();
                LOG.info("WITNESS_ELIGIBLE {} {}", trip, eligible);
            }
        }
        if (arrived == 0 || installed == 0 || trip > 3 || found != null || client.gui.screen() != null
                || client.gui.overlay() != null || !atTarget(client) || pending.get()) return;
        long submitted = System.nanoTime();
        boolean reverse = trip == 2;
        if (++reads > 350) throw new IllegalStateException("Missing terrain pattern");
        pending.set(true);
        try {
            readback(client, submitted, reverse);
        } catch (RuntimeException | Error failure) {
            pending.set(false);
            throw failure;
        }
    }

    private static void readback(Minecraft client, long submitted, boolean reverse) {
        Screenshot.takeScreenshot(client.gameRenderer.mainRenderTarget(), image -> {
            try (image) {
                int w = image.getWidth(), h = image.getHeight();
                int magenta = 0, lime = 0;
                for (int dy = -3; dy <= 3; dy++) {
                    for (int offset = 1; offset <= 5; offset++) {
                        int d = (reverse ? -1 : 1) * (h / 10 + offset * h / 60);
                        int left = image.getPixel(w / 2 - d, h / 2 + dy * h / 30);
                        int right = image.getPixel(w / 2 + d, h / 2 + dy * h / 30);
                        if (red(left) > 40 && red(left) > 1.65 * green(left)
                                && (left & 255) > 1.6 * green(left)) magenta++;
                        if (green(right) > 50 && green(right) > 1.4 * red(right)
                                && green(right) > 1.65 * (right & 255)) lime++;
                    }
                }
                if (magenta >= 30 && lime >= 30)
                    found = new Sample(submitted, System.nanoTime(), magenta, lime, w, h);
                else previousMiss = submitted;
                if (reads <= 3 || reads % 50 == 0)
                    LOG.info("WITNESS_SAMPLE {} {} {} {} {}", reads, magenta, lime,
                        Integer.toHexString(image.getPixel(w / 2 - h / 8, h / 2)),
                        Integer.toHexString(image.getPixel(w / 2 + h / 8, h / 2)));
            } finally {
                pending.set(false);
            }
        });
    }

    private static int red(int rgb) { return rgb >> 16 & 255; }
    private static int green(int rgb) { return rgb >> 8 & 255; }
}
