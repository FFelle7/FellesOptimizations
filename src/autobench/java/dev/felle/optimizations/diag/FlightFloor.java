package dev.felle.optimizations.diag;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import org.slf4j.LoggerFactory;

/** Local marker flight only. The callback owns and closes the image. No image is stored. */
public final class FlightFloor {
    private static volatile FlightFloor active;
    private final String address;
    private final Path output;
    private final AtomicBoolean pending = new AtomicBoolean();
    private final ArrayList<String> rows = new ArrayList<>();
    private long next;
    private int issued;
    private boolean closed;

    FlightFloor(String address, Path output) {
        this.address = address;
        this.output = output;
        rows.add("ms,submitted_ns,ready_ns,x,y,z,yaw,pitch,loaded,marked,halo,eligible,width,height,magenta,blue");
    }

    void start() {
        active = this;
    }

    synchronized void close() {
        active = null;
        if (closed) return;
        closed = true;
        try {
            Files.write(output, rows, StandardOpenOption.CREATE_NEW);
        } catch (IOException e) {
            LoggerFactory.getLogger(FlightFloor.class).error("Flight evidence unavailable", e);
        }
    }

    public static void frame(Minecraft client) {
        FlightFloor probe = active;
        if (probe == null || !client.isSameThread() || client.getCurrentServer() == null
                || !probe.address.equals(client.getCurrentServer().ip) || client.level == null
                || client.level.dimension() != Level.OVERWORLD || client.player == null || !client.player.isSpectator()
                || client.gui.screen() != null || client.gui.overlay() != null || client.isPaused()) return;
        long now = System.nanoTime();
        if (now < probe.next || probe.issued >= 400 || probe.pending.get()) return;
        var player = client.player;
        if (player.getXRot() < 89 || Math.abs(player.getY() - 140) > 1 || Math.abs(player.getZ() - 0.5) > 1) return;
        probe.next = now + 125_000_000;
        int x = player.getBlockX(), z = player.getBlockZ();
        BlockPos at = new BlockPos(x, 4, z);
        var chunks = client.level.getChunkSource();
        boolean loaded = chunks.hasChunk(x >> 4, z >> 4);
        boolean marked = loaded && client.level.getBlockState(at).is(Blocks.CONCRETE.magenta());
        boolean halo = loaded;
        for (int dx = -1; halo && dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) halo &= chunks.hasChunk((x >> 4) + dx, (z >> 4) + dz);
        }
        boolean eligible = loaded && client.levelRenderer.isSectionCompiledAndVisible(at,
                net.minecraft.util.Util.toMillis(client.options.chunkSectionFadeInTime().get()));
        long ns = System.nanoTime();
        String position = "," + player.getX() + "," + player.getY() + "," + player.getZ()
                + "," + player.getYRot() + "," + player.getXRot() + "," + loaded + "," + marked + "," + halo + "," + eligible;
        long wall = System.currentTimeMillis();
        probe.issued++;
        probe.pending.set(true);
        try {
            Screenshot.takeScreenshot(client.gameRenderer.mainRenderTarget(), image -> {
                try (image) {
                    long ready = System.nanoTime();
                    int w = image.getWidth(), h = image.getHeight(), magenta = 0, blue = 0;
                    // Sample 64 points near the nadir. Avoid the reticle and outer HUD.
                    for (int dy = -7; dy <= 7; dy += 2) {
                        for (int dx = -7; dx <= 7; dx += 2) {
                            int d = Math.min(w, h);
                            int pixel = image.getPixel(w / 2 + dx * d / 100, h / 2 + dy * d / 100);
                            int r = pixel >> 16 & 255, g = pixel >> 8 & 255, b = pixel & 255;
                            if (r > 30 && r > 1.55 * g && b > 1.35 * g) magenta++;
                            if (b > 70 && b > r * 1.12 && g > r && b > g) blue++;
                        }
                    }
                    synchronized (probe) {
                        if (!probe.closed) probe.rows.add(wall + "," + ns + "," + ready + position
                                + "," + w + "," + h + "," + magenta + "," + blue);
                    }
                } finally {
                    probe.pending.set(false);
                }
            });
        } catch (RuntimeException failure) {
            probe.pending.set(false);
            probe.close();
            LoggerFactory.getLogger(FlightFloor.class).warn("Flight readback ended early", failure);
        }
    }
}
