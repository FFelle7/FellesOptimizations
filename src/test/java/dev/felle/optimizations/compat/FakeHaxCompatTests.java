package dev.felle.optimizations.compat;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.tools.ToolProvider;

/** Isolated fixture bytecode never ships and never pollutes the launcher's module registry. */
public final class FakeHaxCompatTests {
    private static int passed;

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("occlusion contract check " + (passed + 1));
        passed++;
    }

    private static URLClassLoader registry(boolean incompatible) throws Exception {
        Path dir = Files.createTempDirectory("occlusion-contract-");
        Path root = Files.createDirectories(dir.resolve("fakehax/systems/modules"));
        Path xray = Files.createDirectories(root.resolve("render")).resolve("Xray.java");
        var type = root.resolve("Module.java");
        var registry = root.resolve("Modules.java");
        Files.writeString(type, "package fakehax.systems.modules; public class Module { public boolean on; public boolean isActive(){return on;} }");
        Files.writeString(xray, "package fakehax.systems.modules.render; public class Xray extends fakehax.systems.modules.Module {}");
        Files.writeString(registry, """
            package fakehax.systems.modules;
            public class Modules {
                public static Modules current;
                public static Modules get(){return current;}
                public Module module;
                public Module %s(Class<?> type){return module;}
            }
            """.formatted(incompatible ? "changed" : "get"));
        int result = ToolProvider.getSystemJavaCompiler().run(null,null,null,"-proc:none","-d",dir.toString(),
            type.toString(),registry.toString(),xray.toString());
        if (result != 0) throw new AssertionError("fixture compile");
        try (var files = Files.walk(dir)) {
            files.sorted().forEach(p -> p.toFile().deleteOnExit());
        }
        return new URLClassLoader(new URL[] { dir.toUri().toURL() }, ClassLoader.getPlatformClassLoader());
    }

    public static void main(String[] args) throws Exception {
        var empty = ClassLoader.getPlatformClassLoader();
        check(!FakeHaxCompat.detect("", "", false, empty).inhibited());
        check(!FakeHaxCompat.detect("fclient", "opaque-v1", false, empty).inhibited());
        check(!FakeHaxCompat.detect("fakehax", "opaque-v1", false, empty).inhibited());
        check(FakeHaxCompat.detect("fclient", "", false, empty).inhibited());
        check(FakeHaxCompat.detect("fakehax", "", false, empty).inhibited());
        check(FakeHaxCompat.detect("other", "opaque-v1", false, empty).inhibited());
        check(FakeHaxCompat.detect("fclient", "opaque-v1", true, empty).inhibited());
        check(FakeHaxCompat.detect("fclient", "future-v2", false, empty).inhibited());
        try (var changed = registry(true); var supported = registry(false)) {
            check(FakeHaxCompat.detect("fakehax", "", false, changed).inhibited());
            var standalone = FakeHaxCompat.detect("fakehax", "", false, supported);
            var combined = FakeHaxCompat.detect("fclient", "fakehax-xray-v1", true, supported);
            var unexpected = FakeHaxCompat.detect("fclient", "opaque-v1", false, supported);
            Class<?> type = supported.loadClass("fakehax.systems.modules.Modules");
            Class<?> xray = supported.loadClass("fakehax.systems.modules.render.Xray");
            for (int world = 0; world < 2; world++) {
                check(standalone.inhibited() && combined.inhibited());
                Object registry = type.getConstructor().newInstance();
                type.getField("current").set(null, registry);
                check(combined.inhibited());
                Object module = xray.getConstructor().newInstance();
                type.getField("module").set(registry, module);
                check(!standalone.inhibited() && !combined.inhibited());
                xray.getField("on").set(module,true);
                check(standalone.inhibited() && combined.inhibited() && unexpected.inhibited());
                type.getField("module").set(registry,xray.getConstructor().newInstance());
                check(!combined.inhibited());
                type.getField("current").set(null,null);
            }
        }
        System.out.println("Occlusion contracts: " + passed + " passed, 0 failed");
    }
}
