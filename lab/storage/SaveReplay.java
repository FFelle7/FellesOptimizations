import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Random;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.util.Util;

/** Run only inside a new lab directory. Input is a read-only corpus of offline fake-player records. */
final class SaveReplay {
    private static int cases, controls, batches, large, faults;
    private static long bytes;

    static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    static final class Sink extends OutputStream {
        final IOException error = new IOException("injected partial write");
        final ByteArrayOutputStream data = new ByteArrayOutputStream();
        int calls, failAt;
        boolean failFlush;
        @Override public void write(int a) { throw new AssertionError(); }
        @Override public void write(byte[] b, int off, int len) throws IOException {
            check(len > 0);
            if (++calls == failAt) {
                data.write(b, off, len / 2);
                throw error;
            }
            data.write(b, off, len);
        }
        @Override public void flush() throws IOException {
            if (failFlush) throw error;
        }
    }

    static CompoundTag read(byte[] b) throws IOException {
        return NbtIo.readCompressed(new ByteArrayInputStream(b), NbtAccounter.create(8_388_608));
    }

    static byte[] compare(CompoundTag tag, boolean adversarial) throws Exception {
        var stock = new Sink();
        var batch = new Sink();
        try (var file = new BufferedOutputStream(stock)) {
            NbtIo.writeCompressed(tag, file);
        }
        PlayerSaveBatch.encode(tag, batch);
        byte[] expected = stock.data.toByteArray();
        check(Arrays.equals(expected, batch.data.toByteArray()));
        check(tag.equals(read(batch.data.toByteArray())));
        if (expected.length <= PlayerSaveBatch.CAPACITY) check(batch.calls == 1);
        else { check(batch.calls > 1); large++; }
        controls += stock.calls;
        batches += batch.calls;
        cases++;
        bytes += expected.length;
        if (adversarial) {
            for (int i = 0; i <= batch.calls; i++) {
                var out = new Sink();
                out.failAt = i;
                out.failFlush = i == 0;
                try {
                    PlayerSaveBatch.encode(tag, out);
                    throw new AssertionError();
                } catch (IOException e) {
                    if (e != out.error || out.calls != (i == 0 ? batch.calls : i))
                        throw new AssertionError("fault " + i + " of " + batch.calls + ", calls " + out.calls, e);
                    faults++;
                }
            }
        }
        return expected;
    }

    static void rotate(Path dir, CompoundTag seed) throws Exception {
        var current = dir.resolve("current.dat");
        var backup = dir.resolve("backup.dat");
        var stock = dir.resolve("reference.dat");
        byte[] previous = null;
        for (int cycle = 0; cycle < 4; cycle++) {
            var tag = seed.copy();
            tag.putInt("Cycle51Test", cycle);
            NbtIo.writeCompressed(tag, stock);
            byte[] expected = Files.readAllBytes(stock);
            Path temp = Files.createTempFile(dir, "pending-", ".dat");
            PlayerSaveBatch.writeTemporary(tag, temp);
            check(Arrays.equals(expected, Files.readAllBytes(temp)));
            if (previous != null) {
                check(Arrays.equals(previous, Files.readAllBytes(current)));
                // A failed save must leave both committed files as they were.
                byte[] old = Files.exists(backup) ? Files.readAllBytes(backup) : null;
                try {
                    PlayerSaveBatch.writeTemporary(tag, dir.resolve("missing").resolve("save.dat"));
                    throw new AssertionError();
                } catch (java.nio.file.NoSuchFileException expectedFailure) {
                    check(Arrays.equals(previous, Files.readAllBytes(current)));
                    check(old == null ? !Files.exists(backup) : Arrays.equals(old, Files.readAllBytes(backup)));
                }
            }
            Util.safeReplaceFile(current, temp, backup);
            check(!Files.exists(temp) && Arrays.equals(expected, Files.readAllBytes(current)));
            check(read(Files.readAllBytes(current)).equals(tag));
            if (previous != null) check(Arrays.equals(previous, Files.readAllBytes(backup)));
            previous = expected;
        }
    }

    public static void main(String[] args) throws Exception {
        var dir = Files.createDirectory(Path.of("save-test"));
        CompoundTag seed = null;
        int n = 0;
        try (var files = Files.list(Path.of(args[0]))) {
            for (var file : files.sorted().toList()) {
                check(!Files.isSymbolicLink(file) && file.getFileName().toString().matches("[a-f0-9-]+[.]dat(_old)?"));
                CompoundTag tag = read(Files.readAllBytes(file));
                compare(tag, false);
                if (seed == null) seed = tag;
                n++;
            }
        }
        check(n == 515 && large == 0);
        System.out.println("CORPUS " + cases + " " + bytes + " " + controls + " " + batches);
        int[] lengths = {0, 1, 4095, 8000, 8140, 8150, 8160, 8191, 8192, 8193, 16384, 100000, 1048576};
        for (int length : lengths) {
            byte[] payload = new byte[length];
            new Random(1907L + length).nextBytes(payload);
            var tag = new CompoundTag();
            tag.putByteArray("bytes", payload);
            compare(tag, length <= 100000);
        }
        check(large > 0 && faults > 13);
        rotate(dir, seed);
        System.out.println("STRESS " + (cases - n) + " " + large + " " + faults + " 4");
    }
}
