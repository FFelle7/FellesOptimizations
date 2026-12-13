import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.server.players.NameAndId;
import net.minecraft.util.Util;
import net.minecraft.util.datafix.DataFixers;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.storage.LevelStorageSource;
import net.minecraft.world.level.storage.PlayerDataStorage;

/** Separate JVM per halt. Never point at a game or an existing world. */
final class InterruptSave {
    private static final UUID ID = UUID.fromString("807dd1d1-cc8b-42da-b782-1f93efa067b0");
    private static final Path ROOT = Path.of("sandbox");

    private static void require(boolean valid) {
        if (!valid) throw new AssertionError();
    }

    private static CompoundTag version(int generation) throws IOException {
        var tag = NbtIo.readCompressed(Path.of("fixture.dat"), NbtAccounter.create(8_388_608));
        tag.putInt("SaveLabRevision", generation);
        return tag;
    }

    private static Path directory(int stage) {
        return ROOT.resolve("case" + stage).resolve(LevelResource.PLAYER_DATA_DIR.id());
    }

    private static void halt(int stage) {
        Runtime.getRuntime().halt(70 + stage);
        throw new AssertionError("halt returned");
    }

    private static void interrupt(int stage) throws Exception {
        require(stage >= 1 && stage <= 5 && !Files.exists(ROOT.resolve("case" + stage)));
        Path dir = Files.createDirectories(directory(stage));
        Path current = dir.resolve(ID + ".dat");
        Path backup = dir.resolve(ID + ".dat_old");
        NbtIo.writeCompressed(version(1), backup);
        NbtIo.writeCompressed(version(2), current);
        Path pending = Files.createFile(dir.resolve("pending.dat"));
        if (stage == 1) halt(stage);
        var next = version(3);
        if (stage == 2) {
            try (var file = Files.newOutputStream(pending, StandardOpenOption.SYNC, StandardOpenOption.WRITE)) {
                PlayerSaveBatch.encode(next, new OutputStream() {
                    @Override public void write(int a) { throw new AssertionError(); }
                    @Override public void write(byte[] data, int off, int len) throws IOException {
                        require(len > 1);
                        file.write(data, off, len / 2);
                        halt(2);
                    }
                });
            }
            throw new AssertionError();
        }
        PlayerSaveBatch.writeTemporary(next, pending);
        if (stage == 3) halt(stage);
        if (stage == 4) {
            // Model the backup-only state between the two vanilla renames.
            Files.move(current, backup, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            halt(stage);
        }
        Util.safeReplaceFile(current, pending, backup);
        require(!Files.exists(pending));
        halt(stage);
    }

    private static void reopen() throws Exception {
        SharedConstants.tryDetectVersion();
        var storage = LevelStorageSource.createDefault(ROOT);
        for (int stage = 1; stage <= 5; stage++) {
            Path dir = directory(stage);
            Path current = dir.resolve(ID + ".dat");
            Path backup = dir.resolve(ID + ".dat_old");
            Path pending = dir.resolve("pending.dat");
            byte[] previous = Files.readAllBytes(backup);
            require(read(backup).equals(version(stage < 4 ? 1 : 2)));
            require(Files.exists(current) == (stage != 4));
            require(Files.exists(pending) == (stage != 5));
            if (stage == 1) require(Files.size(pending) == 0);
            if (stage == 2) {
                require(Files.size(pending) > 0);
                try (var file = Files.newInputStream(pending);
                     var gz = new java.util.zip.GZIPInputStream(file)) {
                    gz.transferTo(OutputStream.nullOutputStream());
                    throw new AssertionError("partial gzip was complete");
                } catch (java.io.EOFException expected) {
                    // Interrupted before the compressed body was complete.
                }
            }
            if (stage == 3 || stage == 4) require(read(pending).equals(version(3)));
            try (var access = storage.validateAndCreateAccess("case" + stage)) {
                var store = new PlayerDataStorage(access, DataFixers.getDataFixer());
                var loaded = store.load(new NameAndId(ID, "SaveTest")).orElseThrow();
                int expected = stage == 5 ? 3 : 2;
                require(loaded.equals(version(expected)));
                require(Arrays.equals(previous, Files.readAllBytes(backup)));
                System.out.println("REOPEN " + stage + " " + expected);
            }
        }
    }

    private static CompoundTag read(Path path) throws IOException {
        return NbtIo.readCompressed(path, NbtAccounter.create(8_388_608));
    }

    public static void main(String[] args) throws Exception {
        require(args.length == 1 && Files.isRegularFile(Path.of(".disposable-save-lab")));
        if (args[0].equals("reopen")) reopen();
        else interrupt(Integer.parseInt(args[0]));
    }
}
