package dev.felle.optimizations.tools;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Offline staging and leasing of independent world copies. This entrypoint requires only the JDK. */
public final class ArenaPool {
    private static final String WORLD = "world", MANIFEST = "sha256.txt";

    private ArenaPool() {}

    public static void main(String[] args) throws IOException, InterruptedException {
        if (args.length == 4 && args[0].equals("stage")) {
            System.out.println(stage(Path.of(args[1]), Path.of(args[2]), Long.parseLong(args[3])));
        } else if (args.length >= 5 && args[0].equals("verify")) {
            System.out.println(verify(Path.of(args[1]), UUID.fromString(args[2]), Path.of(args[3]),
                List.of(args).subList(4, args.length)));
        } else if (args.length == 3 && args[0].equals("lease")) {
            System.out.println(lease(Path.of(args[1]), UUID.fromString(args[2])));
        } else {
            throw new IllegalArgumentException("""
                stage <closed-template> <pool> <pool-byte-limit>
                verify <pool> <entry-id> <empty-scratch-root> <verifier-executable> [args...]
                lease <pool> <entry-id>
                The verifier receives its cloned world as the final argument and must exit zero only after reopen and validation.
                """);
        }
    }

    static Path stage(Path template, Path pool, long poolByteLimit) throws IOException {
        if (poolByteLimit <= 0) throw new IllegalArgumentException("Positive pool limit required.");
        Path source = template.toRealPath();
        Path root = pool.toAbsolutePath().normalize();
        if (root.startsWith(source) || source.startsWith(root)) throw new IOException("Template and pool must be separate.");
        Files.createDirectories(root);
        root = root.toRealPath();
        if (root.startsWith(source) || source.startsWith(root)) throw new IOException("Template and pool paths overlap.");
        if (!Files.isRegularFile(source.resolve("level.dat"), LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Template has no regular level.dat.");
        }
        try (FileChannel poolChannel = openLock(root.resolve(".pool.lock")); FileLock ignoredPool = requireLock(poolChannel);
             FileChannel worldChannel = FileChannel.open(source.resolve("session.lock"), StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS); FileLock ignoredWorld = requireLock(worldChannel)) {
            Path staging = directory(root, "staging");
            long remaining;
            // An atomic ready-to-leased move can otherwise race the budget walk. Older
            // tools already take the maintenance lock before any namespace operation.
            try (FileChannel namespace = openLock(root.resolve(".namespace.lock")); FileLock ignored = requireLock(namespace)) {
                remaining = poolByteLimit - bytesIn(root);
            }
            long required = bytesIn(source);
            if (remaining < required) throw new IOException("Arena copy exceeds the pool budget.");
            if (Files.getFileStore(root).getUsableSpace() < required) throw new IOException("Insufficient space for arena copy.");
            Path entry = Files.createDirectory(staging.resolve(UUID.randomUUID().toString()));
            Path copy = Files.createDirectory(entry.resolve(WORLD));
            List<String> expected = copyAndHash(source, copy);
            if (!expected.equals(copyAndHash(copy, null))) throw new IOException("Staged copy disagrees with source manifest.");
            Files.write(entry.resolve(MANIFEST), expected, StandardOpenOption.CREATE_NEW);
            return entry;
        }
    }

    static Path verify(Path pool, UUID id, Path scratchRoot, List<String> verifier) throws IOException, InterruptedException {
        Path root = pool.toRealPath();
        Path scratch = scratchRoot.toRealPath();
        if (scratch.startsWith(root) || root.startsWith(scratch)) throw new IOException("Verifier scratch and pool must be separate.");
        try (var files = Files.list(scratch)) {
            if (files.findAny().isPresent()) throw new IOException("Verifier scratch root must be empty.");
        }
        try (FileChannel channel = openLock(root.resolve(".pool.lock")); FileLock ignored = requireLock(channel)) {
            Path entry = directory(root, "staging").resolve(id.toString());
            Path world = entry.resolve(WORLD);
            ensureDirectory(entry);
            ensureDirectory(world);
            List<String> expected = Files.readAllLines(entry.resolve(MANIFEST));
            if (!expected.equals(copyAndHash(world, null))) throw new IOException("Staged arena does not match manifest.");
            Path verifyWorld = Files.createDirectory(scratch.resolve(id.toString()));
            if (!expected.equals(copyAndHash(world, verifyWorld))) throw new IOException("Verification copy disagrees with manifest.");
            ArrayList<String> command = new ArrayList<>(verifier);
            command.add(verifyWorld.toString());
            Process process = new ProcessBuilder(command).directory(scratch.toFile()).inheritIO().start();
            int exit;
            try {
                if (!process.waitFor(20, TimeUnit.MINUTES)) {
                    throw new IOException("Arena verifier timed out.");
                }
                exit = process.exitValue();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw interrupted;
            } finally {
                if (process.isAlive()) terminateAndWait(process);
            }
            if (exit != 0) throw new IOException("Arena verifier exited with " + exit);
            if (!expected.equals(copyAndHash(world, null))) throw new IOException("Staged arena changed during verification.");
            try (FileChannel namespace = openLock(root.resolve(".namespace.lock")); FileLock ignoredNamespace = requireLock(namespace)) {
                Path ready = directory(root, "ready").resolve(id.toString());
                return Files.move(entry, ready, StandardCopyOption.ATOMIC_MOVE);
            }
        }
    }

    static Path lease(Path pool, UUID id) throws IOException {
        Path root = pool.toRealPath();
        try (FileChannel channel = openLock(root.resolve(".namespace.lock")); FileLock ignored = requireLock(channel)) {
            Path ready = directory(root, "ready").resolve(id.toString());
            ensureDirectory(ready);
            Path leased = directory(root, "leased").resolve(id.toString());
            if (Files.exists(leased, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Arena is already leased.");
            return Files.move(ready, leased, StandardCopyOption.ATOMIC_MOVE).resolve(WORLD);
        }
    }

    private static void terminateAndWait(Process process) {
        process.destroyForcibly();
        boolean interrupted = Thread.interrupted();
        try {
            while (true) {
                try {
                    process.waitFor();
                    return;
                } catch (InterruptedException again) {
                    interrupted = true;
                }
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    private static Path directory(Path root, String name) throws IOException {
        Path child = root.resolve(name);
        if (!Files.exists(child, LinkOption.NOFOLLOW_LINKS)) Files.createDirectory(child);
        ensureDirectory(child);
        return child;
    }

    private static void ensureDirectory(Path path) throws IOException {
        if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Expected a regular directory: " + path);
    }

    private static FileChannel openLock(Path path) throws IOException {
        return FileChannel.open(path, StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
    }

    private static FileLock requireLock(FileChannel channel) throws IOException {
        try {
            FileLock lock = channel.tryLock();
            if (lock != null) return lock;
        } catch (java.nio.channels.OverlappingFileLockException ignored) {
            // Another operation owns this lock in this JVM.
        }
        throw new IOException("World or pool is in use.");
    }

    private static long bytesIn(Path root) throws IOException {
        try (var paths = Files.walk(root)) {
            long bytes = 0;
            for (var pathsIterator = paths.iterator(); pathsIterator.hasNext();) {
                Path path = pathsIterator.next();
                if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) bytes = Math.addExact(bytes, Files.size(path));
            }
            return bytes;
        }
    }

    private static List<String> copyAndHash(Path source, Path destination) throws IOException {
        ArrayList<String> manifest = new ArrayList<>();
        try (var paths = Files.walk(source)) {
            for (var entries = paths.iterator(); entries.hasNext();) {
                Path file = entries.next();
                if (source.equals(file)) continue;
                Path relative = source.relativize(file);
                if (relative.getNameCount() == 1 && relative.toString().equals("session.lock")) continue;
                Path output = destination == null ? null : destination.resolve(relative);
                if (Files.isDirectory(file, LinkOption.NOFOLLOW_LINKS)) {
                    if (output != null) Files.createDirectory(output);
                } else if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                    String portable = relative.toString().replace(file.getFileSystem().getSeparator(), "/");
                    if (portable.indexOf('\n') >= 0 || portable.indexOf('\r') >= 0) throw new IOException("Unsupported world file name.");
                    if (output != null) Files.copy(file, output, LinkOption.NOFOLLOW_LINKS);
                    manifest.add(hash(file) + "  " + portable);
                } else {
                    throw new IOException("World contains a nonregular entry: " + relative);
                }
            }
        }
        manifest.sort(Comparator.naturalOrder());
        return manifest;
    }

    private static String hash(Path path) throws IOException {
        MessageDigest sha256;
        try {
            sha256 = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
        try (var input = new DigestInputStream(Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS), sha256)) {
            input.transferTo(java.io.OutputStream.nullOutputStream());
        }
        return HexFormat.of().formatHex(sha256.digest());
    }
}
