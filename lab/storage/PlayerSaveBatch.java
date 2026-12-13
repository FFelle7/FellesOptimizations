import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Objects;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;

/**
 * Development fixture for the private temporary player file only. The caller owns replacement.
 * The codec owns this staging stream. Intermediate codec flushes cannot publish a save.
 * No sharing, async publication, re-encoding, extra flush on failure or change to SYNC.
 */
final class PlayerSaveBatch extends OutputStream {
    static final int CAPACITY = 8192;
    private final OutputStream file;
    private final byte[] pending = new byte[CAPACITY];
    private int used;
    private boolean closed;
    private boolean failed;
    private IOException writeError;

    private PlayerSaveBatch(OutputStream file) {
        this.file = file;
    }

    static void writeTemporary(CompoundTag tag, Path temp) throws IOException {
        try (var file = Files.newOutputStream(temp, StandardOpenOption.SYNC, StandardOpenOption.WRITE,
                StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING)) {
            encode(tag, file);
        }
    }

    static void encode(CompoundTag tag, OutputStream file) throws IOException {
        var batch = new PlayerSaveBatch(file);
        try {
            NbtIo.writeCompressed(tag, batch);
        } catch (IOException codecFailure) {
            // GZIP can write from finish() during exception unwinding, masking the original
            // output failure. Never retry a partially successful file operation.
            throw batch.writeError != null ? batch.writeError : codecFailure;
        }
        // Only a successful encoder return allows the final write. Never drain from close().
        batch.drain();
        file.flush();
    }

    private void emit(byte[] bytes, int off, int len) throws IOException {
        failed = true;
        try {
            file.write(bytes, off, len);
            failed = false;
        } catch (IOException error) {
            writeError = error;
            throw error;
        }
    }

    private void drain() throws IOException {
        if (failed) throw new IOException("Previous write failed");
        if (used == 0) return;
        int n = used;
        used = 0;
        emit(pending, 0, n);
    }

    private void writable() throws IOException {
        if (failed || closed) throw new IOException("Player save stream no longer writable");
    }

    @Override public void write(int value) throws IOException {
        writable();
        if (used == pending.length) drain();
        pending[used++] = (byte) value;
    }

    @Override public void write(byte[] bytes, int off, int len) throws IOException {
        writable();
        Objects.checkFromIndexSize(off, len, bytes.length);
        if (len > pending.length - used) drain();
        if (len >= pending.length) {
            emit(bytes, off, len);
        } else {
            System.arraycopy(bytes, off, pending, used, len);
            used += len;
        }
    }

    @Override public void close() {
        closed = true;
    }
}
