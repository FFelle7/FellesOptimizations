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
    private String markerIdentity;

    public CrashGuard(Path marker) { this.marker = marker; }

    /** Checks for a leftover marker, then writes a fresh one. Returns true when the previous launch died early. */
    public boolean begin() {
        previousLaunchFailed = !Files.notExists(marker, java.nio.file.LinkOption.NOFOLLOW_LINKS);
        markerIdentity = null;
        previousStartedAt = previousLaunchFailed ? "?" : null;
        try {
            String expected = null;
            if (previousLaunchFailed) {
                if (!Files.isRegularFile(marker, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return true;
                byte[] original = Files.readAllBytes(marker);
                previousStartedAt = new String(original, StandardCharsets.UTF_8).trim();
                expected = SettingsFiles.digest(original);
            }
            markerIdentity = SettingsFiles.publish(marker, Instant.now().toString(), true, expected);
        } catch (IOException ignored) {
            // A read-only config folder just means no crash guard.
        }
        return previousLaunchFailed;
    }

    /** The client reached its menu: this launch counts as good. */
    public void reachedMenu() {
        try {
            if (markerIdentity != null && SettingsFiles.matches(marker, markerIdentity)) Files.deleteIfExists(marker);
        } catch (IOException ignored) { }
    }

    public boolean previousLaunchFailed() { return previousLaunchFailed; }

    public String previousStartedAt() { return previousStartedAt; }

    /** Optional startup experiments must be protected by this exact launch. */
    public boolean ownsStartupMarker() {
        if (previousLaunchFailed || markerIdentity == null) return false;
        try {
            return SettingsFiles.matches(marker, markerIdentity);
        } catch (IOException | RuntimeException unavailable) {
            return false;
        }
    }

    public Path marker() { return marker; }
}
