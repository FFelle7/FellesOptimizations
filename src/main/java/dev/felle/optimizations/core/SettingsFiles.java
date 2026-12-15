package dev.felle.optimizations.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.IOException;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** Configuration owner only. Publish the entire new document or keep the existing file. */
public final class SettingsFiles {
    private SettingsFiles() {}

    static String digest(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    static boolean matches(Path file, String identity) throws IOException {
        if (identity == null) return Files.notExists(file);
        return Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)
            && digest(Files.readAllBytes(file)).equals(identity);
    }

    static boolean writable(Path file) {
        if (file.getFileSystem().isReadOnly()) return false;
        if (Files.notExists(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return true;
        if (!Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return false;
        // A restricted Windows token may misreport Files.isWritable even on files created here.
        // Opening without CREATE or TRUNCATE verifies access without changing the existing bytes.
        try (var ignored = FileChannel.open(file, StandardOpenOption.WRITE, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            return true;
        } catch (IOException ignored) {
            return false;
        }
    }

    /** A settings write must not collapse duplicate keys or interpret malformed JSON as a valid opt-in. */
    public static JsonObject readObject(String text) throws IOException {
        JsonElement value = readJson(text);
        if (!value.isJsonObject()) throw new IOException("Expected a settings object");
        return value.getAsJsonObject();
    }

    public static JsonArray readArray(String text) throws IOException {
        JsonElement value = readJson(text);
        if (!value.isJsonArray()) throw new IOException("Expected a settings array");
        return value.getAsJsonArray();
    }

    private static JsonElement readJson(String text) throws IOException {
        try (JsonReader reader = new JsonReader(new StringReader(text))) {
            reader.setStrictness(Strictness.STRICT);
            JsonElement value = readValue(reader, 0);
            if (reader.peek() != JsonToken.END_DOCUMENT) throw new IOException("Extra text after settings");
            return value;
        }
    }

    private static JsonElement readValue(JsonReader reader, int depth) throws IOException {
        if (depth > 64) throw new IOException("Settings nested too deeply");
        if (reader.peek() == JsonToken.BEGIN_OBJECT) {
            JsonObject object = new JsonObject();
            reader.beginObject();
            while (reader.hasNext()) {
                String key = reader.nextName();
                if (object.has(key)) throw new IOException("Repeated key at " + reader.getPath());
                object.add(key, readValue(reader, depth+1));
            }
            reader.endObject();
            return object;
        }
        if (reader.peek() == JsonToken.BEGIN_ARRAY) {
            JsonArray array = new JsonArray();
            reader.beginArray();
            while (reader.hasNext()) array.add(readValue(reader, depth+1));
            reader.endArray();
            return array;
        }
        return JsonParser.parseReader(reader);
    }

    public static void write(Path file, String text) throws IOException {
        publish(file, text, false, null);
    }

    static String publish(Path file, String text, boolean checkIdentity, String identity) throws IOException {
        if (file.getFileSystem().isReadOnly()) throw new IOException("Settings filesystem is read-only");
        Path parent = file.toAbsolutePath().getParent();
        Files.createDirectories(parent);
        Path staging = Files.createTempFile(parent, file.getFileName() + "-", ".tmp");
        try {
            byte[] data = text.getBytes(StandardCharsets.UTF_8);
            try (var channel = FileChannel.open(staging, StandardOpenOption.WRITE)) {
                var buffer = ByteBuffer.wrap(data);
                while (buffer.hasRemaining()) channel.write(buffer);
                channel.force(true);
            }
            if (checkIdentity && !matches(file, identity)) throw new IOException("Settings changed on disk. Restart before retrying.");
            if (!writable(file))
                throw new IOException("Settings destination cannot be replaced");
            Files.move(staging, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            return digest(data);
        } finally {
            Files.deleteIfExists(staging);
        }
    }
}
