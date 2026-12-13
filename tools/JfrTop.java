import java.nio.file.Path;
import java.util.*;
import java.util.stream.Collectors;
import jdk.jfr.consumer.*;

/**
 * Usage: java JfrTop.java <file.jfr> [threadName] [topN]
 * Prints, for one thread: sample counts, top self methods, top inclusive methods (each method counted once per
 * sample), and inclusive counts for interesting Minecraft areas. Also prints per-thread sample totals.
 */
public class JfrTop {
    public static void main(String[] args) throws Exception {
        Path file = Path.of(args[0]);
        String thread = args.length > 1 ? args[1] : "Render thread";
        int top = args.length > 2 ? Integer.parseInt(args[2]) : 45;
        Map<String, Integer> perThread = new HashMap<>();
        Map<String, Integer> self = new HashMap<>(), incl = new HashMap<>(), area = new LinkedHashMap<>();
        Map<String, Integer> nativeSelf = new HashMap<>();
        // Optional caller analysis: -Dcallers=method1,method2 prints the 3-frame caller chains of each method.
        String[] callerTargets = System.getProperty("callers", "").isEmpty() ? new String[0] : System.getProperty("callers").split(",");
        // Optional child analysis: -Dunder=method prints the inclusive share of each direct callee under that method.
        String under = System.getProperty("under", "");
        Map<String, Integer> children = new HashMap<>();
        int underSamples = 0;
        Map<String, Map<String, Integer>> callers = new LinkedHashMap<>();
        for (String c : callerTargets) callers.put(c, new HashMap<>());
        int samples = 0, nativeSamples = 0;
        String[][] areas = {
            {"entity extract (LevelExtractor.extractVisibleEntities)", "net.minecraft.client.renderer.extract.LevelExtractor.extractVisibleEntities"},
            {"  avatar/player extractRenderState", "net.minecraft.client.renderer.entity.player.AvatarRenderer.extractRenderState"},
            {"  living extractRenderState", "net.minecraft.client.renderer.entity.LivingEntityRenderer.extractRenderState"},
            {"  item model resolve (ItemModelResolver)", "net.minecraft.client.renderer.item.ItemModelResolver."},
            {"  shadow extract", "net.minecraft.client.renderer.entity.EntityRenderer.extractShadow"},
            {"  isEntityVisible", "net.minecraft.client.renderer.extract.LevelExtractor.isEntityVisible"},
            {"entity submit (EntityRenderDispatcher.submit)", "net.minecraft.client.renderer.entity.EntityRenderDispatcher.submit"},
            {"  name tags (submitNameDisplay)", "net.minecraft.client.renderer.entity.EntityRenderer.submitNameDisplay"},
            {"  layers: armor", "net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer"},
            {"  layers: held items", "net.minecraft.client.renderer.entity.layers.ItemInHandLayer"},
            {"  layers: cape", "net.minecraft.client.renderer.entity.layers.CapeLayer"},
            {"feature/node rendering (FeatureRenderDispatcher)", "net.minecraft.client.renderer.feature."},
            {"  model part render", "net.minecraft.client.model.geom.ModelPart.render"},
            {"  text (Font)", "net.minecraft.client.gui.Font."},
            {"particles extract", "net.minecraft.client.particle.ParticleEngine.extract"},
            {"particles tick", "net.minecraft.client.particle.ParticleEngine.tick"},
            {"client tick (Minecraft.tick)", "net.minecraft.client.Minecraft.tick"},
            {"  entity ticks (ClientLevel.tickEntities)", "net.minecraft.client.multiplayer.ClientLevel.tickEntities"},
            {"  packets (PacketProcessor)", "net.minecraft.network.PacketProcessor.processQueuedPackets"},
            {"  sounds (SoundManager/SoundEngine)", "net.minecraft.client.sounds."},
            {"HUD/GUI (Gui/Hud)", "net.minecraft.client.gui.Hud."},
            {"terrain (Sodium)", "net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer"},
            {"FellesVisuals", "dev.felle.visuals."},
            {"FakeHax", "fakehax."},
            {"FellesOptimizations", "dev.felle.optimizations."},
            {"GPU backend (renderpearl/blaze3d)", "com.mojang.renderpearl."},
        };
        for (String[] a : areas) area.put(a[0], 0);
        try (RecordingFile rf = new RecordingFile(file)) {
            while (rf.hasMoreEvents()) {
                RecordedEvent e = rf.readEvent();
                String type = e.getEventType().getName();
                boolean exec = type.equals("jdk.ExecutionSample"), nat = type.equals("jdk.NativeMethodSample");
                if (!exec && !nat) continue;
                RecordedThread t = e.getThread("sampledThread");
                String name = t == null ? "?" : t.getJavaName();
                if (name == null) name = "?";
                if (exec) perThread.merge(name.replaceAll("\\d+$", "#"), 1, Integer::sum);
                if (!thread.equals(name)) continue;
                RecordedStackTrace st = e.getStackTrace();
                if (st == null || st.getFrames().isEmpty()) continue;
                List<RecordedFrame> frames = st.getFrames();
                if (nat) {
                    nativeSamples++;
                    nativeSelf.merge(m(frames.get(0)), 1, Integer::sum);
                    continue;
                }
                samples++;
                self.merge(m(frames.get(0)), 1, Integer::sum);
                Set<String> seen = new HashSet<>();
                for (RecordedFrame f : frames) {
                    String mm = m(f);
                    if (seen.add(mm)) incl.merge(mm, 1, Integer::sum);
                }
                for (String[] a : areas) {
                    for (String mm : seen) {
                        if (mm.startsWith(a[1])) { area.merge(a[0], 1, Integer::sum); break; }
                    }
                }
                if (!under.isEmpty()) {
                    for (int i = frames.size() - 1; i >= 0; i--) {
                        if (m(frames.get(i)).equals(under)) {
                            underSamples++;
                            children.merge(i == 0 ? "(self)" : m(frames.get(i - 1)), 1, Integer::sum);
                            break;
                        }
                    }
                }
                for (String c : callerTargets) {
                    for (int i = 0; i < frames.size(); i++) {
                        if (m(frames.get(i)).equals(c)) {
                            StringBuilder chain = new StringBuilder();
                            for (int j = i + 1; j <= Math.min(frames.size() - 1, i + 4); j++) chain.append(j > i + 1 ? " <- " : "").append(m(frames.get(j)));
                            callers.get(c).merge(chain.toString(), 1, Integer::sum);
                            break;
                        }
                    }
                }
            }
        }
        System.out.println("Execution samples per thread (top 15):");
        perThread.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue().reversed()).limit(15)
            .forEach(x -> System.out.printf("  %6d  %s%n", x.getValue(), x.getKey()));
        System.out.printf("%nThread '%s': %d Java samples, %d native samples%n", thread, samples, nativeSamples);
        System.out.println("\nAreas (inclusive % of Java samples):");
        final int total = Math.max(1, samples);
        area.forEach((k, v) -> System.out.printf("  %5.1f%%  %s%n", v * 100.0 / total, k));
        System.out.println("\nTop self methods:");
        print(self, top, total);
        System.out.println("\nTop inclusive methods:");
        print(incl, top + 30, total);
        System.out.println("\nTop native self methods:");
        print(nativeSelf, 15, Math.max(1, nativeSamples));
        if (!under.isEmpty()) {
            System.out.printf("%nDirect callees of %s (%d samples, %% of all thread samples):%n", under, underSamples);
            print(children, 25, total);
        }
        for (var e : callers.entrySet()) {
            System.out.println("\nCallers of " + e.getKey() + ":");
            print(e.getValue(), 8, total);
        }
    }

    static String m(RecordedFrame f) {
        RecordedMethod method = f.getMethod();
        return method.getType().getName() + "." + method.getName();
    }

    static void print(Map<String, Integer> map, int n, int total) {
        map.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue().reversed()).limit(n)
            .forEach(x -> System.out.printf("  %5.1f%%  %6d  %s%n", x.getValue() * 100.0 / total, x.getValue(), x.getKey()));
    }
}
