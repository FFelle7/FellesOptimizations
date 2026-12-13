package dev.felle.optimizations.diag;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** Client-owner-only rolling trace of chunk installation and queued light application. */
public final class ClientChunkTrace {
    private static final Sample[] RING = new Sample[4096];
    private static boolean recording;
    private static long epoch, total;
    // The chunk class is shared with the integrated server. Only the owning client install can record reads.
    private static final ThreadLocal<Install> ACTIVE_INSTALL = new ThreadLocal<>();

    private ClientChunkTrace() {}

    public static boolean recording() { return recording; }

    public static void start() {
        reset();
        recording = true;
    }

    public static void stop() { recording = false; }

    public static void reset() {
        epoch++;
        total = 0;
        Arrays.fill(RING, null);
    }

    public static Install beginInstall() {
        Install install = new Install(ACTIVE_INSTALL.get(), System.nanoTime());
        ACTIVE_INSTALL.set(install);
        return install;
    }

    public static Install currentInstall() { return ACTIVE_INSTALL.get(); }

    public static void endInstall(Install install) {
        if (install.previous == null) ACTIVE_INSTALL.remove();
        else ACTIVE_INSTALL.set(install.previous);
    }

    static Sample installed(int x, int z, long began) {
        return installed(x, z, new Install(null, began));
    }

    public static Sample installed(int x, int z, Install install) {
        long sequence = total++;
        Sample sample = new Sample(epoch, sequence, x, z, install.began, System.nanoTime(), install.sections, install.sectionNanos);
        RING[slot(sequence)] = sample;
        return sample;
    }

    public static void applied(Sample sample, long began) {
        if (sample.epoch != epoch || RING[slot(sample.sequence)] != sample) return;
        sample.lightBegan = began;
        sample.lightEnded = System.nanoTime();
    }

    public static List<String> report() {
        List<String> out = new ArrayList<>();
        long[] install = new long[RING.length], queue = new long[RING.length], apply = new long[RING.length];
        long[] sections = new long[RING.length];
        int installed = 0, lit = 0, decoded = 0, sectionReads = 0;
        for (Sample sample : RING) {
            if (sample == null) continue;
            install[installed++] = sample.installed - sample.began;
            if (sample.sections > 0) {
                sections[decoded++] = sample.sectionNanos;
                sectionReads += sample.sections;
            }
            if (sample.lightEnded == 0) continue;
            queue[lit] = sample.lightBegan - sample.installed;
            apply[lit++] = sample.lightEnded - sample.lightBegan;
        }
        out.add(String.format(Locale.ROOT, "Chunk trace %s. %d installed, %d light callbacks, %d overwritten.",
            recording ? "recording" : "stopped", installed, lit, total - installed));
        out.add("p95 install: " + p95(install, installed) + ", wait for light callback: " + p95(queue, lit)
            + ", light callback: " + p95(apply, lit) + ".");
        out.add("p95 section reads per install: " + p95(sections, decoded) + " (" + sectionReads
            + " reads across " + decoded + " chunks).");
        out.add("Server, transport, mesh, GPU and first-visible stages are unavailable in this trace.");
        return out;
    }

    private static int slot(long sequence) { return (int) (sequence & (RING.length - 1)); }

    private static String p95(long[] samples, int length) {
        if (length == 0) return "unavailable";
        Arrays.sort(samples, 0, length);
        return String.format(Locale.ROOT, "%.3f ms", samples[(int) Math.ceil(length * 0.95) - 1] / 1e6);
    }

    public static final class Install {
        final Install previous;
        final long began;
        int sections;
        long sectionNanos;

        private Install(Install previous, long began) {
            this.previous = previous;
            this.began = began;
        }

        public void sectionRead(long nanos) {
            sections++;
            sectionNanos += nanos;
        }
    }

    public static final class Sample {
        final long epoch, sequence, began, installed;
        final int x, z, sections;
        final long sectionNanos;
        long lightBegan, lightEnded;

        Sample(long epoch, long sequence, int x, int z, long began, long installed, int sections, long sectionNanos) {
            this.epoch = epoch;
            this.sequence = sequence;
            this.x = x;
            this.z = z;
            this.began = began;
            this.installed = installed;
            this.sections = sections;
            this.sectionNanos = sectionNanos;
        }
    }
}
