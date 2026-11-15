package dev.felle.optimizations.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

/**
 * Boot marker: written when the game starts loading, deleted once the client reaches its menu.
 * If the marker is still there on the next launch, that launch died during startup, so the next one
 * starts with SAFE features only.
 */
public final class CrashGuard {
    private final Path marker;
    private boolean previousLaunchFailed;
    private String previousStartedAt;

    public CrashGuard(Path marker) { this.marker = marker; }

    /** Checks for a leftover marker, then writes a fresh one. Returns true when the previous launch died early. */
    public boolean begin() {
        previousLaunchFailed = Files.exists(marker);
        if (previousLaunchFailed) {
            try { previousStartedAt = Files.readString(marker, StandardCharsets.UTF_8).trim(); } catch (IOException ignored) { previousStartedAt = "?"; }
        }
        try {
            Files.createDirectories(marker.getParent());
            Files.writeString(marker, Instant.now().toString(), StandardCharsets.UTF_8);
        } catch (IOException ignored) {
            // A read-only config folder just means no crash guard.
        }
        return previousLaunchFailed;
    }

    /** The client reached its menu: this launch counts as good. */
    public void reachedMenu() {
        try { Files.deleteIfExists(marker); } catch (IOException ignored) { }
    }

    public boolean previousLaunchFailed() { return previousLaunchFailed; }

    public String previousStartedAt() { return previousStartedAt; }

    public Path marker() { return marker; }
}
