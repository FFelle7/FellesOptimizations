package dev.felle.optimizations.core;

import static dev.felle.optimizations.TestSupport.check;

import dev.felle.optimizations.TestSupport;
import java.io.IOException;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/** Temporary config fixtures only. No loader, game process, context or installed settings. */
public final class StorageSessionTests {
    private StorageSessionTests() {}

    private static final class Fixture implements AutoCloseable {
        final Path directory = Files.createTempDirectory("fo-storage-");
        final Path boot = Files.writeString(directory.resolve("test.boot"), "startup");
        final Path marker = directory.resolve(StorageSession.FILE);
        final Path saved = directory.resolve("saved");
        final Object owner = new Object();
        StorageSession session;

        Fixture() throws IOException {}

        void start() throws IOException {
            session = StorageSession.acquire(boot, owner);
        }

        String rejected() throws IOException {
            try {
                var invalid = StorageSession.acquire(boot, new Object());
                invalid.finish(null, false);
                throw new AssertionError("Unexpected second owner");
            } catch (IOException | OverlappingFileLockException expected) {
                // A failed admission must neither mutate the shared data nor select storage.
                return StorageSession.blockReason(expected);
            }
        }

        @Override public void close() throws IOException {
            if (session != null) session.finish(null, false);
            Files.deleteIfExists(marker);
            Files.deleteIfExists(saved);
            Files.deleteIfExists(boot);
            Files.delete(directory);
        }
    }

    public static void register(TestSupport tests) {
        tests.test("startup must be protected and a foreign record must survive rejection", () -> {
            try (var f = new Fixture()) {
                Files.delete(f.boot);
                f.rejected();
                check(Files.notExists(f.marker), "Missing startup marker armed storage");
                Files.writeString(f.boot, "startup");
                Files.writeString(f.marker, "foreign");
                f.rejected();
                check("foreign".equals(Files.readString(f.marker)), "Foreign record changed");
                Files.delete(f.marker);
                Files.createDirectory(f.marker);
                f.rejected();
                check(Files.isDirectory(f.marker), "Directory replaced");
            }
        });
        tests.test("active owner survives menu, busy rejection and a clean restart", () -> {
            try (var f = new Fixture()) {
                f.start();
                byte[] active = Files.readAllBytes(f.marker);
                check(f.rejected().equals("storage session busy"), "Missing lock diagnostic");
                check(Arrays.equals(active, Files.readAllBytes(f.marker)), "Busy session changed");
                Files.delete(f.boot);
                check(Arrays.equals(active, Files.readAllBytes(f.marker)), "Menu retired storage");
                f.session.contextDestroyed(f.owner, true);
                check(f.session.finish(f.owner, true), "Clean close failed");
                byte[] clean = Files.readAllBytes(f.marker);
                check(!Arrays.equals(active, clean), "Missing clean receipt");
                check(!f.session.finish(f.owner, true), "Duplicate close");
                Files.writeString(f.boot, "new startup");
                f.start();
                check(!Arrays.equals(active, Files.readAllBytes(f.marker)), "Reused session identity");
                f.session.contextDestroyed(f.owner, true);
                check(f.session.finish(f.owner, true), "Second clean close failed");
            }
        });
        tests.test("a fault or ambiguous close stays blocked until offline recovery", () -> {
            for (int scenario = 0; scenario < 6; scenario++) {
                try (var f = new Fixture()) {
                    f.start();
                    byte[] active = Files.readAllBytes(f.marker);
                    if (scenario != 0) f.session.contextDestroyed(scenario == 1 ? new Object() : f.owner,
                            scenario != 2);
                    if (scenario == 3) f.session.contextDestroyed(f.owner, true);
                    check(!f.session.finish(scenario == 4 ? new Object() : f.owner, scenario != 5),
                            "Unverified shutdown accepted " + scenario);
                    check(f.rejected().equals("storage session unclean"), "Missing crash diagnostic");
                    check(Arrays.equals(active, Files.readAllBytes(f.marker)), "Fault marker cleared");
                    Files.move(f.marker, f.saved);
                    f.start();
                    f.session.contextDestroyed(f.owner, true);
                    check(f.session.finish(f.owner, true), "Offline recovery failed");
                    check(Arrays.equals(active, Files.readAllBytes(f.saved)), "Old evidence changed");
                }
            }
        });
        tests.test("malformed clean receipts are never reused and diagnostics omit private paths", () -> {
            try (var f = new Fixture()) {
                for (String id : new String[]{"00000000-0000-0000-8000-000000000000",
                        "00000000-0000-4000-c000-000000000000", "short"}) {
                    String record = "FellesOptimizations NVIDIA storage v1 C " + id + "\n";
                    Files.writeString(f.marker, record);
                    check(f.rejected().equals("storage session malformed"), "Accepted malformed UUID");
                    check(record.equals(Files.readString(f.marker)), "Changed invalid receipt");
                }
                check(StorageSession.blockReason(new IOException(f.marker.toString()))
                        .equals("storage session unavailable"), "Exposed filesystem details");
            }
        });
        tests.test("identical replacement does not leave a clean receipt on the renamed handle", () -> {
            try (var f = new Fixture()) {
                f.start();
                byte[] active = Files.readAllBytes(f.marker);
                Files.move(f.marker, f.saved);
                Files.write(f.marker, active);
                f.session.contextDestroyed(f.owner, true);
                check(!f.session.finish(f.owner, true), "Copied marker accepted");
                check(Arrays.equals(active, Files.readAllBytes(f.saved))
                        && Arrays.equals(active, Files.readAllBytes(f.marker)), "Incorrect clean receipt");
                f.rejected();
            }
        });
        tests.test("lost and replaced records never receive a clean receipt", () -> {
            try (var f = new Fixture()) {
                f.start();
                Files.move(f.marker, f.saved);
                Files.writeString(f.marker, "different owner");
                f.session.contextDestroyed(f.owner, true);
                check(!f.session.finish(f.owner, true), "Replaced record accepted");
                check("different owner".equals(Files.readString(f.marker)), "Replacement overwritten");
            }
            try (var f = new Fixture()) {
                f.start();
                Files.move(f.marker, f.saved);
                check(!f.session.finish(null, false), "Fault marked clean");
                check(Arrays.equals(Files.readAllBytes(f.saved), Files.readAllBytes(f.marker)),
                        "Missing fault record was not restored");
                f.rejected();
            }
        });
    }
}
