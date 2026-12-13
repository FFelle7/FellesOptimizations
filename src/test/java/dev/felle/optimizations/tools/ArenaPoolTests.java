package dev.felle.optimizations.tools;

import dev.felle.optimizations.TestSupport;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.UUID;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.Executors;
import static dev.felle.optimizations.TestSupport.check;

public final class ArenaPoolTests {
    public static void main(String[] args) throws Exception {
        if (args.length == 2) {
            runVerifier(Path.of(args[0]));
            return;
        }
        TestSupport tests = new TestSupport("ArenaPool");
        tests.test("stage makes independent copies under the disk limit", () -> {
            Path root = Files.createTempDirectory("arena-pool");
            Path pristine = world(root);
            Path pool = root.resolve("pool");
            Path first = ArenaPool.stage(pristine, pool, 4096);
            Path second = ArenaPool.stage(pristine, pool, 4096);
            check(!first.equals(second), "unique staging directories");
            Files.writeString(first.resolve("world/region/r.0.0.mca"), "edited");
            check(Files.readString(pristine.resolve("region/r.0.0.mca")).equals("region"), "template safe");
            check(Files.readString(second.resolve("world/region/r.0.0.mca")).equals("region"), "second copy safe");
            check(!Files.exists(first.resolve("world/session.lock")), "transient lock omitted");
            UUID id = UUID.fromString(second.getFileName().toString());
            expectIo(() -> ArenaPool.lease(pool, id));
        });
        tests.test("stage refuses a locked template and a small pool budget", () -> {
            Path root = Files.createTempDirectory("arena-lock");
            Path pristine = world(root);
            try (var channel = FileChannel.open(pristine.resolve("session.lock"), StandardOpenOption.WRITE);
                 var lock = channel.lock()) {
                expectIo(() -> ArenaPool.stage(pristine, root.resolve("pool"), 4096));
            }
            expectIo(() -> ArenaPool.stage(pristine, root.resolve("pool"), 1));
        });
        tests.test("lease a ready arena during a different entry's external verification", () -> {
            Path root = Files.createTempDirectory("arena-concurrent");
            Path pristine = world(root);
            Path pool = root.resolve("pool");
            UUID ready = UUID.fromString(ArenaPool.stage(pristine, pool, 4096).getFileName().toString());
            UUID verifying = UUID.fromString(ArenaPool.stage(pristine, pool, 4096).getFileName().toString());
            Path gate = Files.createDirectory(root.resolve("gate"));
            ArenaPool.verify(pool, ready, Files.createDirectory(root.resolve("verify-a")), verifier(gate));
            Files.delete(gate.resolve("started"));
            Files.createFile(gate.resolve("hold"));
            try (var executor = Executors.newSingleThreadExecutor()) {
                var pending = executor.submit(() ->
                    ArenaPool.verify(pool, verifying, Files.createDirectory(root.resolve("verify-b")), verifier(gate)));
                try {
                    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
                    while (!Files.exists(gate.resolve("started")) && !pending.isDone() && System.nanoTime() < deadline) {
                        Thread.sleep(10);
                    }
                    check(Files.exists(gate.resolve("started")), "external verifier started");
                    expectIo(() -> ArenaPool.lease(pool, verifying));
                    Process first = leaseProcess(pool, ready, root.resolve("first-lease.log"));
                    Process second = leaseProcess(pool, ready, root.resolve("second-lease.log"));
                    check(first.waitFor(15, TimeUnit.SECONDS) && second.waitFor(15, TimeUnit.SECONDS), "lease processes exited");
                    check((first.exitValue() == 0) != (second.exitValue() == 0), "exactly one lease succeeded");
                    Path leased = pool.resolve("leased").resolve(ready.toString()).resolve("world");
                    check(Files.readString(leased.resolve("region/r.0.0.mca")).equals("region"), "verified copy intact");
                    Files.writeString(leased.resolve("region/r.0.0.mca"), "match edit");
                    check(Files.readString(pristine.resolve("region/r.0.0.mca")).equals("region"), "pristine template intact");
                    expectIo(() -> ArenaPool.lease(pool, ready));
                } finally {
                    Files.delete(gate.resolve("hold"));
                }
                check(Files.isDirectory(pending.get(15, TimeUnit.SECONDS)), "second verification published");
            }
        });
        tests.finish();
    }

    private static List<String> verifier(Path gate) {
        return List.of(ProcessHandle.current().info().command().orElseThrow(), "-cp",
            System.getProperty("java.class.path"), ArenaPoolTests.class.getName(), gate.toString());
    }

    private static Process leaseProcess(Path pool, UUID ready, Path log) throws IOException {
        return new ProcessBuilder(ProcessHandle.current().info().command().orElseThrow(), "-cp",
            System.getProperty("java.class.path"), ArenaPool.class.getName(), "lease", pool.toString(), ready.toString())
            .redirectErrorStream(true).redirectOutput(log.toFile()).start();
    }

    private static void runVerifier(Path gate) throws Exception {
        Files.createFile(gate.resolve("started"));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (Files.exists(gate.resolve("hold"))) {
            if (System.nanoTime() >= deadline) throw new IOException("Verifier test gate timed out");
            Thread.sleep(10);
        }
    }

    private static Path world(Path root) throws IOException {
        Path pristine = Files.createDirectory(root.resolve("pristine"));
        Files.writeString(pristine.resolve("level.dat"), "level");
        Files.createFile(pristine.resolve("session.lock"));
        Files.createDirectory(pristine.resolve("region"));
        Files.writeString(pristine.resolve("region/r.0.0.mca"), "region");
        return pristine;
    }

    private static void expectIo(IoAction action) throws IOException {
        try {
            action.run();
            throw new AssertionError("Expected IOException");
        } catch (IOException expected) {
            // Expected refusal.
        }
    }

    @FunctionalInterface
    private interface IoAction { void run() throws IOException; }
}
