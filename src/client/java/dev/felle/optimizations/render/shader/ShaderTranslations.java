package dev.felle.optimizations.render.shader;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.LongAdder;
import java.util.zip.CRC32;

/** Owned by one GL recompiler. Never cache modules, native memory or GL names. */
public final class ShaderTranslations {
    private static final int LIMIT = 8 * 1024 * 1024;
    private static final int MAX_DISK_WRITES = 1024;
    private static final byte[] MAGIC = new byte[]{'F', 'S', 'H', '1'};
    private static final LongAdder hits = new LongAdder(), misses = new LongAdder(),
            bypasses = new LongAdder(), evictions = new LongAdder(), outputs = new LongAdder(),
            diskHits = new LongAdder(), diskMisses = new LongAdder(), diskWrites = new LongAdder(),
            diskCorrupt = new LongAdder();
    private static volatile Path diskCacheDir;

    public static void configureDiskCache(Path dir) {
        diskCacheDir = dir;
    }

    public static Path diskCacheDir() {
        return diskCacheDir;
    }
    private record Key(ByteBuffer code, String stage, String entry, String flags, int hash) {
        @Override public int hashCode() { return hash; }
        int weight(String text) {
            return 384 + code.remaining() + 2 * (stage.length() + entry.length() + flags.length() + text.length());
        }
    }
    private final LinkedHashMap<Key,String> entries = new LinkedHashMap<>(64, .75f, true);
    private static final Map<ShaderTranslations,Boolean> live = new java.util.WeakHashMap<>();
    private int bytes;
    private long generation;

    public ShaderTranslations() {
        synchronized (live) { live.put(this, true); }
    }

    private static long[] inspect(boolean invalidate) {
        long[] totals = new long[2];
        synchronized (live) {
            for (var owner : live.keySet()) {
                synchronized (owner.entries) {
                    if (invalidate) {
                        owner.generation++;
                        owner.entries.clear();
                        owner.bytes = 0;
                    }
                    totals[0] += owner.entries.size();
                    totals[1] += owner.bytes;
                }
            }
        }
        return totals;
    }

    public static void clearAll() { inspect(true); }

    @FunctionalInterface
    public interface Compile<E extends Exception> { String compile() throws E; }

    public <E extends Exception> String translate(ByteBuffer code, String stage, String entry,
                                                  Compile<E> original) throws E {
        return translate(code, stage, entry, "default", original);
    }

    public <E extends Exception> String translate(ByteBuffer code, String stage, String entry,
                                                  String variantFlags, Compile<E> original) throws E {
        if (code == null || !code.isDirect() || !code.hasRemaining() || (code.remaining() & 3) != 0
                || code.remaining() > LIMIT / 4 || stage == null || stage.length() > 128
                || entry == null || entry.length() > 1024) {
            bypasses.increment();
            return original.compile();
        }
        String flags = variantFlags == null ? "" : variantFlags;
        // ByteBuffer equality compares all remaining bytes. Never put this caller-owned view in the map.
        int hash = 31 * (31 * (31 * code.hashCode() + stage.hashCode()) + entry.hashCode()) + flags.hashCode();
        long expected;
        synchronized (entries) {
            expected = generation;
            String cached = entries.get(new Key(code, stage, entry, flags, hash));
            if (cached != null) {
                hits.increment();
                return cached;
            }
        }
        byte[] copy = new byte[code.remaining()];
        code.get(code.position(), copy);
        Path cacheRoot = diskCacheDir;
        String diskKey = cacheRoot != null ? diskKey(copy, stage, entry, flags) : null;
        if (diskKey != null) {
            String fromDisk = readDisk(cacheRoot, diskKey);
            if (fromDisk != null) {
                diskHits.increment();
                storeMemory(copy, stage, entry, flags, hash, expected, fromDisk);
                return fromDisk;
            }
            diskMisses.increment();
        }
        misses.increment();
        // Keep driver and native work outside the map lock. Concurrent misses may compile twice.
        String result = original.compile();
        if (result == null || result.isEmpty() || result.length() > LIMIT / 4) return result;
        storeMemory(copy, stage, entry, flags, hash, expected, result);
        if (diskKey != null && diskWrites.sum() < MAX_DISK_WRITES) {
            writeDisk(cacheRoot, diskKey, result);
        }
        return result;
    }

    private void storeMemory(byte[] copy, String stage, String entry, String flags, int hash, long expected, String result) {
        Key owned = new Key(ByteBuffer.wrap(copy).asReadOnlyBuffer(), stage, entry, flags, hash);
        synchronized (entries) {
            if (generation == expected && entries.putIfAbsent(owned, result) == null) {
                bytes += owned.weight(result);
                while (bytes > LIMIT || entries.size() > 512) {
                    var first = entries.pollFirstEntry();
                    bytes -= first.getKey().weight(first.getValue());
                    evictions.increment();
                }
            }
        }
    }

    private static String diskKey(byte[] spv, String stage, String entry, String flags) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update("v1\0".getBytes(StandardCharsets.UTF_8));
            md.update(flags.getBytes(StandardCharsets.UTF_8));
            md.update((byte) 0);
            md.update(stage.getBytes(StandardCharsets.UTF_8));
            md.update((byte) 0);
            md.update(entry.getBytes(StandardCharsets.UTF_8));
            md.update((byte) 0);
            md.update(spv);
            return HexFormat.of().formatHex(md.digest());
        } catch (NoSuchAlgorithmException e) {
            return null;
        }
    }

    private static Path diskFile(Path root, String hex) {
        return root.resolve(hex.substring(0, 2)).resolve(hex + ".glsl");
    }

    private static String readDisk(Path root, String hex) {
        Path file = diskFile(root, hex);
        if (!Files.isRegularFile(file)) return null;
        try {
            byte[] raw = Files.readAllBytes(file);
            if (raw.length < 9 || raw.length > (LIMIT / 4) + 8
                    || raw[0] != MAGIC[0] || raw[1] != MAGIC[1] || raw[2] != MAGIC[2] || raw[3] != MAGIC[3]) {
                diskCorrupt.increment();
                Files.deleteIfExists(file);
                return null;
            }
            int expectedCrc = ((raw[4] & 0xFF) << 24) | ((raw[5] & 0xFF) << 16) | ((raw[6] & 0xFF) << 8) | (raw[7] & 0xFF);
            CRC32 crc = new CRC32();
            crc.update(raw, 8, raw.length - 8);
            if ((int) crc.getValue() != expectedCrc) {
                diskCorrupt.increment();
                Files.deleteIfExists(file);
                return null;
            }
            String glsl = new String(raw, 8, raw.length - 8, StandardCharsets.UTF_8);
            return glsl.isEmpty() ? null : glsl;
        } catch (IOException e) {
            return null;
        }
    }

    private static void writeDisk(Path root, String hex, String glsl) {
        byte[] payload = glsl.getBytes(StandardCharsets.UTF_8);
        if (payload.length == 0 || payload.length > LIMIT / 4) return;
        Path file = diskFile(root, hex);
        Path parent = file.getParent();
        Path tmp = parent.resolve(hex + "." + Thread.currentThread().threadId() + ".tmp");
        try {
            Files.createDirectories(parent);
            CRC32 crc = new CRC32();
            crc.update(payload);
            int c = (int) crc.getValue();
            byte[] out = new byte[8 + payload.length];
            System.arraycopy(MAGIC, 0, out, 0, 4);
            out[4] = (byte) (c >>> 24);
            out[5] = (byte) (c >>> 16);
            out[6] = (byte) (c >>> 8);
            out[7] = (byte) c;
            System.arraycopy(payload, 0, out, 8, payload.length);
            Files.write(tmp, out);
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicUnsupported) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
            diskWrites.increment();
        } catch (IOException ignored) {
            try { Files.deleteIfExists(tmp); } catch (IOException ignored2) {}
        }
    }

    public static void checkedOutput() { outputs.increment(); }
    public static Map<String,Long> health() {
        long[] totals = inspect(false);
        var out = new LinkedHashMap<String, Long>();
        out.put("entries", totals[0]);
        out.put("estimatedBytes", totals[1]);
        out.put("hits", hits.sum());
        out.put("misses", misses.sum());
        out.put("bypasses", bypasses.sum());
        out.put("evictions", evictions.sum());
        out.put("nativeOutputsChecked", outputs.sum());
        out.put("diskHits", diskHits.sum());
        out.put("diskMisses", diskMisses.sum());
        out.put("diskWrites", diskWrites.sum());
        out.put("diskCorrupt", diskCorrupt.sum());
        return java.util.Collections.unmodifiableMap(out);
    }
}
