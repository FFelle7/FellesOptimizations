package dev.felle.optimizations.render;

import dev.felle.optimizations.render.shader.ShaderTranslations;
import java.nio.ByteBuffer;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.ArrayList;

public final class ShaderTranslationTests {
    public static void main(String[] args) throws Exception {
        var translations = new ShaderTranslations();
        var input = ByteBuffer.allocateDirect(12).position(4).limit(8);
        var duplicate = ByteBuffer.allocateDirect(4);
        assert translations.translate(input, "vertex", "main", () -> "one").equals("one");
        assert input.position() == 4 && input.limit() == 8;
        input.putInt(4, 17);
        assert translations.translate(input, "vertex", "main", () -> "two").equals("two");
        assert translations.translate(duplicate, "vertex", "main", () -> "bad").equals("one");
        // Equal hash, distinct bytes.
        duplicate.put(0, (byte)-31).put(1, (byte)1);
        assert duplicate.hashCode() == ByteBuffer.allocate(4).hashCode();
        assert translations.translate(duplicate, "vertex", "main", () -> "different").equals("different");
        assert translations.translate(input, "fragment", "main", () -> "three").equals("three");
        assert translations.translate(input, "vertex", "other", () -> "four").equals("four");
        assert new ShaderTranslations().translate(input, "vertex", "main", () -> "five").equals("five");
        try {
            translations.translate(input, "vertex", "failed", () -> { throw new Exception("expected"); });
            throw new AssertionError();
        } catch (Exception ex) { assert ex.getMessage().equals("expected"); }
        assert translations.translate(input, "vertex", "failed", () -> "fixed").equals("fixed");
        try (var pool = Executors.newFixedThreadPool(4)) {
            var tasks = new ArrayList<Future<?>>();
            for (int i=0; i<4096; i++) {
                int key = 100 + i % 1024;
                tasks.add(pool.submit(() -> {
                    var bytes = ByteBuffer.allocateDirect(4).putInt(0, key);
                    var name = Integer.toString(key);
                    assert translations.translate(bytes, "vertex", "main", () -> name).equals(name);
                }));
            }
            for (var task: tasks) task.get();
        }
        assert ShaderTranslations.health().get("evictions") > 0;
        translations.translate(input, "vertex", "reload", () -> {
            ShaderTranslations.clearAll();
            return "old";
        });
        assert ShaderTranslations.health().get("estimatedBytes") == 0;
        assert ShaderTranslations.health().get("entries") == 0;
        assert translations.translate(input, "vertex", "reload", () -> "new").equals("new");

        // Persistent disk cache: warm hit across fresh instances, variant isolation, and CRC32 corruption recovery.
        var diskDir = java.nio.file.Files.createTempDirectory("fo-shader-disk");
        ShaderTranslations.configureDiskCache(diskDir);
        try {
            var spv = ByteBuffer.allocateDirect(8).putInt(0, 0x07230203).putInt(4, 42);
            var cold = new ShaderTranslations();
            assert cold.translate(spv, "VERTEX", "main", "dp1_mac0_dbg0", () -> "#version 330\nvoid main(){}").equals("#version 330\nvoid main(){}");
            assert ShaderTranslations.health().get("diskWrites") >= 1;
            var warm = new ShaderTranslations();
            assert warm.translate(spv, "VERTEX", "main", "dp1_mac0_dbg0", () -> { throw new AssertionError("should hit disk"); })
                .equals("#version 330\nvoid main(){}");
            assert ShaderTranslations.health().get("diskHits") >= 1;
            // Distinct variant flags must not alias cached GLSL.
            assert warm.translate(spv, "VERTEX", "main", "dp0_mac0_dbg0", () -> "#version 330\n// no-dp")
                .equals("#version 330\n// no-dp");
            // Corrupt every cached file and verify clean recovery.
            try (var stream = java.nio.file.Files.walk(diskDir)) {
                for (var p : stream.filter(java.nio.file.Files::isRegularFile).toList()) {
                    var bytes = java.nio.file.Files.readAllBytes(p);
                    bytes[bytes.length - 1] ^= 0x5A;
                    java.nio.file.Files.write(p, bytes);
                }
            }
            var afterCorrupt = new ShaderTranslations();
            assert afterCorrupt.translate(spv, "VERTEX", "main", "dp1_mac0_dbg0", () -> "#version 330\n// recovered")
                .equals("#version 330\n// recovered");
            assert ShaderTranslations.health().get("diskCorrupt") >= 1;
        } finally {
            ShaderTranslations.configureDiskCache(null);
        }
        System.out.println("Shader translation identity, eviction, concurrency, disk cache, failures passed");
    }
}
