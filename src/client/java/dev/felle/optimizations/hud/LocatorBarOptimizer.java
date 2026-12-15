package dev.felle.optimizations.hud;

import dev.felle.optimizations.FellesOptimizationsClient;
import dev.felle.optimizations.core.Features;
import dev.felle.optimizations.core.Setting;
import dev.felle.optimizations.mixin.hud.locator.ClientWaypointManagerAccessor;
import com.mojang.blaze3d.platform.NativeImage;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.waypoints.ClientWaypointManager;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.waypoints.PartialTickSupplier;
import net.minecraft.world.waypoints.TrackedWaypoint;

/**
 * Replaces the locator bar's per-frame waypoint walk. Render thread only.
 *
 * <p>Vanilla sorts every player waypoint by distance each frame with a comparator that builds new vectors on every
 * comparison, then draws one 9x9 icon (and maybe an arrow) per player, farthest first. Hundreds of icons on a
 * 182-pixel bar pile up, and the GUI checks each new element against the earlier ones.
 *
 * <p>{@code locator_bar_merge} (SAFE): distances are computed once and sorted stably (same order as vanilla). An icon
 * is skipped when a nearer, later-drawn icon has the same position, the same sprite and the same arrow: the locator
 * sprites have only fully opaque or fully clear pixels (checked at runtime from the resource packs), so the later
 * icon covers the earlier one exactly and the picture is identical.
 *
 * <p>{@code locator_bar_limit} (VISUAL): only the nearest {@code locator_bar_max_icons} waypoints are drawn.
 */
public final class LocatorBarOptimizer {
    private static final Identifier ARROW_UP = Identifier.withDefaultNamespace("hud/locator_bar_arrow_up");
    private static final Identifier ARROW_DOWN = Identifier.withDefaultNamespace("hud/locator_bar_arrow_down");
    private static final Map<Identifier, Boolean> BINARY_ALPHA = new HashMap<>();
    public static long iconsDrawn, iconsMerged, iconsLimited;
    private static volatile int lastDrawn, lastMerged, lastLimited;

    private LocatorBarOptimizer() {}

    private record Entry(TrackedWaypoint waypoint, double distanceSq, int index) {}
    private record Key(int x, Identifier sprite, TrackedWaypoint.PitchDirection pitch) {}

    /** True when this frame's walk should go through {@link #forEach}. */
    public static boolean handles() {
        return Features.LOCATOR_BAR_MERGE.active() || Features.LOCATOR_BAR_LIMIT.active();
    }

    public static void forEach(ClientWaypointManager manager, Entity fromEntity, Consumer<TrackedWaypoint> consumer,
                               GuiGraphicsExtractor graphics, DeltaTracker deltaTracker) {
        Map<?, TrackedWaypoint> all = ((ClientWaypointManagerAccessor) manager).fellesopt$waypoints();
        Entry[] entries = new Entry[all.size()];
        int n = 0;
        for (TrackedWaypoint w : all.values()) {
            if (n == entries.length) entries = Arrays.copyOf(entries, n * 2 + 1);
            entries[n] = new Entry(w, w.distanceSquared(fromEntity), n);
            n++;
        }
        // Farthest first, like vanilla's reversed comparingDouble; Arrays.sort on objects is stable.
        Arrays.sort(entries, 0, n, (a, b) -> Double.compare(b.distanceSq, a.distanceSq));
        int from = 0;
        int limited = 0;
        if (Features.LOCATOR_BAR_LIMIT.active()) {
            int max = Setting.LOCATOR_BAR_MAX_ICONS.get();
            if (n > max) {
                limited = n - max;
                from = n - max;
            }
        }
        boolean[] skip = Features.LOCATOR_BAR_MERGE.active() ? coveredIcons(entries, from, n, fromEntity, graphics, deltaTracker) : null;
        int drawn = 0, merged = 0;
        for (int i = from; i < n; i++) {
            if (skip != null && skip[i]) {
                merged++;
                continue;
            }
            drawn++;
            consumer.accept(entries[i].waypoint);
        }
        lastDrawn = drawn;
        lastMerged = merged;
        lastLimited = limited;
        iconsDrawn += drawn;
        iconsMerged += merged;
        iconsLimited += limited;
    }

    /** Marks icons that a later (nearer) identical icon covers pixel for pixel. Mirrors vanilla's drawing math. */
    private static boolean[] coveredIcons(Entry[] entries, int from, int n, Entity cameraEntity, GuiGraphicsExtractor graphics,
                                          DeltaTracker deltaTracker) {
        boolean[] skip = new boolean[n];
        Minecraft mc = Minecraft.getInstance();
        Level level = cameraEntity.level();
        var tickRateManager = level.tickRateManager();
        PartialTickSupplier partialTicks = entity -> deltaTracker.getGameTimeDeltaPartialTick(!tickRateManager.isEntityFrozen(entity));
        int screenMiddle = Mth.ceil((graphics.guiWidth() - 9) / 2.0F);
        Set<Key> seen = new HashSet<>();
        boolean arrowsBinary = binaryAlpha(ARROW_UP) && binaryAlpha(ARROW_DOWN);
        for (int i = n - 1; i >= from; i--) {
            TrackedWaypoint w = entries[i].waypoint;
            if (w.id().left().map(uuid -> uuid.equals(cameraEntity.getUUID())).orElse(false)) continue;
            double angle = w.yawAngleToCamera(level, mc.gameRenderer.mainCamera(), partialTicks);
            if (angle <= -60.0 || angle > 60.0) continue;
            var style = mc.gui.hud.getWaypointStyles().get(w.icon().style);
            Identifier sprite = style.sprite(Mth.sqrt((float) w.distanceSquared(cameraEntity)));
            var pitch = w.pitchDirectionToCamera(level, mc.gameRenderer, partialTicks);
            if (!binaryAlpha(sprite) || (pitch != TrackedWaypoint.PitchDirection.NONE && !arrowsBinary)) continue;
            Key key = new Key(screenMiddle + Mth.floor(angle * 173.0 / 2.0 / 60.0), sprite, pitch);
            if (!seen.add(key)) skip[i] = true;
        }
        return skip;
    }

    /** True when the GUI sprite's PNG has only alpha 0 and 255 (cached; unknown counts as false). */
    static boolean binaryAlpha(Identifier sprite) {
        Boolean known = BINARY_ALPHA.get(sprite);
        if (known != null) return known;
        boolean result = false;
        Identifier file = sprite.withPath(p -> "textures/gui/sprites/" + p + ".png");
        try {
            var resources = Minecraft.getInstance().getResourceManager();
            var resource = resources.getResource(file);
            if (resource.isPresent() && resources.getResource(file.withPath(p -> p + ".mcmeta")).isEmpty()) {
                try (InputStream in = resource.get().open(); NativeImage image = NativeImage.read(in)) {
                    result = true;
                    for (int y = 0; y < image.getHeight() && result; y++) {
                        for (int x = 0; x < image.getWidth(); x++) {
                            int a = image.getPixel(x, y) >>> 24;
                            if (a != 0 && a != 255) { result = false; break; }
                        }
                    }
                }
            }
        } catch (Throwable t) {
            FellesOptimizationsClient.LOG.debug("FellesOptimizations: could not read locator sprite {}", sprite, t);
        }
        BINARY_ALPHA.put(sprite, result);
        return result;
    }

    public static void clear() { BINARY_ALPHA.clear(); }

    public static int lastFrameDrawn() { return lastDrawn; }
    public static int lastFrameMerged() { return lastMerged; }
    public static int lastFrameLimited() { return lastLimited; }

    /** For the stats line. */
    public static List<String> lines() {
        List<String> out = new ArrayList<>();
        out.add(String.format(java.util.Locale.ROOT, "locator bar: last frame %d icons drawn, %d merged, %d over the limit; total %d / %d / %d",
            lastDrawn, lastMerged, lastLimited, iconsDrawn, iconsMerged, iconsLimited));
        return out;
    }

    static boolean same(Object a, Object b) { return Objects.equals(a, b); }
}
