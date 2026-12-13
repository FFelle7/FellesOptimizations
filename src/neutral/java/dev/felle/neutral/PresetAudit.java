package dev.felle.neutral;

import com.google.gson.Gson;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;
import net.minecraft.client.Minecraft;
import org.slf4j.LoggerFactory;

/** Captures the packaged client's settings without linking any FO implementation into the driver. */
final class PresetAudit {
    private PresetAudit() {}

    @SuppressWarnings("unchecked")
    static boolean step(Minecraft client, String test, int index, Path undo) throws Exception {
        if (!Boolean.getBoolean("fellesopt.neutralBackground")) throw new IllegalStateException("Hidden lab only");
        var type = Class.forName("dev.felle.optimizations.diag.PerformancePreset");
        var values = new TreeMap<>((Map<String, String>) type.getMethod("currentSettings").invoke(null));
        values.put("graphicsPreset", client.options.graphicsPreset().get().name());
        var boot = Class.forName("dev.felle.optimizations.core.Boot");
        var disabled = (java.util.Set<String>) boot.getMethod("disabledParticles").invoke(null);
        values.put("disabledParticles", new Gson().toJson(disabled.stream().sorted().toList()));
        LoggerFactory.getLogger("FellesPresetAudit").info("PRESET_SAMPLE {} {} {} {}",
                test, index, Files.isRegularFile(undo), new Gson().toJson(values));
        if (index == 0) {
            switch (test) {
                case "audit-apply" -> client.player.connection.sendCommand("fellesopt preset apply emergency");
                case "audit-missing", "audit-restore", "audit-safe" -> client.player.connection.sendCommand("fellesopt preset undo");
                case "audit-reopen" -> { return true; }
                default -> throw new IllegalArgumentException(test);
            }
            return false;
        }
        if (test.equals("audit-apply") && index == 1) {
            client.player.connection.sendCommand("fellesopt preset apply low");
            return false;
        }
        return true;
    }
}
