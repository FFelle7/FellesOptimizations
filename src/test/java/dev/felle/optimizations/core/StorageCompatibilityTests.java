package dev.felle.optimizations.core;

import static dev.felle.optimizations.TestSupport.check;
import static dev.felle.optimizations.core.StorageCompatibility.*;

import dev.felle.optimizations.TestSupport;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Synthetic loader snapshots. No game, graphics context, launcher or file access. */
public final class StorageCompatibilityTests {
    public static void main(String[] args) {
        var t = new TestSupport("StorageCompatibility");
        t.test("opt-in is client only and obeys safe mode", () -> {
            check(startup(true, false, true, false).isEmpty(), "client");
            check(!startup(false, false, true, false).isEmpty(), "off");
            check(!startup(true, true, true, false).isEmpty(), "safe");
            check(!startup(true, false, false, false).isEmpty(), "server");
            check(!startup(true, false, true, true).isEmpty(), "development");
        });
        t.test("exact course and gameplay inventories", () -> {
            var mods = inventory();
            // FClient no longer nests the four Meteor libraries.
            check(mods.size() == (TestSupport.FCLIENT ? 54 : 58) && validate(mods.values()).isEmpty(), "course");
            check("1.3.2-beta.1-rc.3".equals(mods.get("fclient").version()), "build");
            check("0.165.0+26.3".equals(mods.get("fabric-api").version()), "API");
            mods.remove("coursemeasurement");
            check(validate(mods.values()).isEmpty(), "gameplay");
            check(jarName(Path.of("LIB.JaR")) && !jarName(Path.of("lib.jar.disabled")), "extension");
        });
        t.test("all required entries, parents, origins and versions are checked", () -> {
            var mods = inventory();
            for (Node n : List.copyOf(mods.values())) {
                String id = n.id();
                mods.remove(id);
                if (!id.equals("coursemeasurement")) check(!validate(mods.values()).isEmpty(), "missing " + id);
                mods.put(id, new Node(id, "different", n.parent(), n.source(), n.sha256()));
                check(!validate(mods.values()).isEmpty(), "version " + id);
                mods.put(id, new Node(id, n.version(), "wrong", n.source(), n.sha256()));
                check(!validate(mods.values()).isEmpty(), "parent " + id);
                Source changed = n.source() == Source.JAR ? Source.NESTED : Source.JAR;
                mods.put(id, new Node(id, n.version(), n.parent(), changed, n.sha256()));
                check(!validate(mods.values()).isEmpty(), "origin " + id);
                mods.put(id, n);
            }
        });
        t.test("reject altered JARs, unknown mods and duplicates", () -> {
            for (String id : List.of("sodium", "fabric-api")) {
                var mods = inventory();
                Node n = mods.get(id);
                check(n.sha256().length() == 64, id);
                mods.put(id, new Node(id, n.version(), n.parent(), n.source(), "0".repeat(64)));
                check(validate(mods.values()).contains("digest"), id);
            }
            var mods = new ArrayList<>(inventory().values());
            mods.add(mods.getFirst());
            check(validate(mods).contains("duplicate"), "duplicate");
            mods.removeLast();
            mods.add(new Node("unreviewed", "1", "fclient", Source.NESTED, ""));
            check(validate(mods).contains("unreviewed"), "unknown");
        });
        dev.felle.optimizations.render.gpu.MappingFailureChecks.register(t);
        t.test("persistent storage requires explicit opt-in and accepts a forced stock override", () -> {
            check(!request(java.util.Map.of(), null), "default");
            var cfg = FeatureConfig.parse("{\"experimental\":{\"nvidia_storage_lab\":true}}", false);
            check(request(cfg.experimental(), null), "config");
            check(!request(cfg.experimental(), "false"), "disabled");
            check(!request(cfg.experimental(), "unknown"), "unknown");
            check(request(java.util.Map.of(), "true"), "property");
            check(!request(java.util.Map.of(CONFIG, false), null), "opt out");
        });
        t.test("storage requires the exact startup marker", () -> {
            var dir = java.nio.file.Files.createTempDirectory("fo-boot-owner-");
            var path = dir.resolve("marker");
            try {
                var guard = new CrashGuard(path);
                check(!guard.ownsStartupMarker(), "unstarted");
                check(!guard.begin() && guard.ownsStartupMarker(), "started");
                java.nio.file.Files.writeString(path, "different");
                check(!guard.ownsStartupMarker(), "replaced");
                guard.reachedMenu();
                check(java.nio.file.Files.readString(path).equals("different"), "foreign marker removed");
                check(guard.begin() && !guard.ownsStartupMarker(), "prior fault");
                guard.reachedMenu();
            } finally {
                java.nio.file.Files.deleteIfExists(path);
                java.nio.file.Files.delete(dir);
            }
        });
        t.test("a recorder requires the isolated course and a reviewed binary", () -> {
            String full = "eeb531217c99fc36758fecbeb505c5768fcfde5d831932910730234d7e14b6cb";
            check(recorder(true, full), "full");
            check(!recorder(false, full), "ordinary profile");
            check(!recorder(true, "0".repeat(64)), "unknown course");
        });
        StorageSessionTests.register(t);
        t.test("hardware capability profile classifies NVIDIA, AMD, Intel, Gen7, software, DX12 and low-end systems", () -> {
            var fullGl = new HardwareCapabilityProfile.GlCaps(true, true, true, true, true, true, 12288);
            var igpuGl = new HardwareCapabilityProfile.GlCaps(true, true, true, true, true, true, -1);
            var oldGl = new HardwareCapabilityProfile.GlCaps(false, false, true, false, false, false, -1);
            var hiSys = new HardwareCapabilityProfile.SystemSpec(12, 5L * HardwareCapabilityProfile.GIB, "Windows 11", "amd64");
            var lowSys = new HardwareCapabilityProfile.SystemSpec(2, 2L * HardwareCapabilityProfile.GIB, "Windows 11", "amd64");
            var midSys = new HardwareCapabilityProfile.SystemSpec(4, 3L * HardwareCapabilityProfile.GIB, "Linux", "amd64");

            // Physically qualified RTX 5070 + 621.47 + Win11 auto-enables (never by vendor alone); other RTX 30/40/50 stay opt-in EXPERIMENTAL.
            var nv5070 = HardwareCapabilityProfile.evaluate("NVIDIA Corporation", "NVIDIA GeForce RTX 5070/PCIe/SSE2", "3.3.0 NVIDIA 621.47", fullGl, hiSys);
            check(nv5070.vendor() == HardwareCapabilityProfile.GpuVendor.NVIDIA && nv5070.gpuClass() == HardwareCapabilityProfile.GpuClass.DISCRETE, "nv5070 class");
            check(nv5070.driver().atLeast(621, 47), "nv5070 driver parse");
            check(nv5070.decision("nvidia_persistent_storage").tier() == HardwareCapabilityProfile.FeatureTier.SUPPORTED_AUTO, "nv5070 qualified auto");
            var nv4070 = HardwareCapabilityProfile.evaluate("NVIDIA Corporation", "NVIDIA GeForce RTX 4070/PCIe/SSE2", "4.6.0 NVIDIA 566.36", fullGl, hiSys);
            check(nv4070.decision("nvidia_persistent_storage").tier() == HardwareCapabilityProfile.FeatureTier.EXPERIMENTAL, "other rtx opt-in only");
            check(nv5070.decision("cow_light_storage").tier() == HardwareCapabilityProfile.FeatureTier.SUPPORTED_AUTO, "cow auto");
            check(nv5070.recommendedRingSlots(6) == 6, "nv5070 ring slots");

            // Older NVIDIA GTX 1060 or older driver falls back safely.
            var nv1060 = HardwareCapabilityProfile.evaluate("NVIDIA Corporation", "NVIDIA GeForce GTX 1060 6GB/PCIe/SSE2", "4.6.0 NVIDIA 536.23", fullGl, midSys);
            check(nv1060.decision("nvidia_persistent_storage").tier() == HardwareCapabilityProfile.FeatureTier.UNSUPPORTED_FALLBACK, "gtx1060 fallback");

            // AMD discrete and AMD iGPU: native RenderPearl storage, compact ring on iGPU.
            var amdDgpu = HardwareCapabilityProfile.evaluate("ATI Technologies Inc.", "AMD Radeon RX 7800 XT", "4.6.0 Core Profile Context 24.10.1", fullGl, hiSys);
            check(amdDgpu.vendor() == HardwareCapabilityProfile.GpuVendor.AMD && amdDgpu.gpuClass() == HardwareCapabilityProfile.GpuClass.DISCRETE, "amd dgpu");
            check(amdDgpu.decision("nvidia_persistent_storage").tier() == HardwareCapabilityProfile.FeatureTier.SUPPORTED_AUTO, "amd native storage");
            var amdIgpu = HardwareCapabilityProfile.evaluate("AMD", "AMD Radeon 780M Graphics", "4.6 (Core Profile) Mesa 24.2.0", igpuGl, lowSys);
            check(amdIgpu.gpuClass() == HardwareCapabilityProfile.GpuClass.INTEGRATED && amdIgpu.recommendedRingSlots(6) == 3, "amd igpu compact");

            // Intel Arc discrete, Intel Iris Xe iGPU, and legacy Intel Gen 7.
            var intelArc = HardwareCapabilityProfile.evaluate("Intel", "Intel(R) Arc(TM) A770 Graphics", "4.6.0 - Build 31.0.101.5590", fullGl, hiSys);
            check(intelArc.vendor() == HardwareCapabilityProfile.GpuVendor.INTEL && intelArc.gpuClass() == HardwareCapabilityProfile.GpuClass.DISCRETE, "intel arc");
            var intelXe = HardwareCapabilityProfile.evaluate("Intel", "Intel(R) Iris(R) Xe Graphics", "4.6.0 - Build 31.0.101.5333", igpuGl, midSys);
            check(intelXe.gpuClass() == HardwareCapabilityProfile.GpuClass.INTEGRATED && !intelXe.isIntelGen7(), "intel xe");
            var intelGen7 = HardwareCapabilityProfile.evaluate("Intel", "Intel(R) HD Graphics 4000", "4.0.0 - Build 10.18.10.5161", oldGl, lowSys);
            check(intelGen7.isIntelGen7() && intelGen7.decision("nvidia_persistent_storage").tier() == HardwareCapabilityProfile.FeatureTier.KNOWN_INCOMPATIBLE, "gen7 excluded");

            // Software renderer and GL-on-DX12 fail closed.
            var soft = HardwareCapabilityProfile.evaluate("Mesa", "llvmpipe (LLVM 18.1.3, 256 bits)", "4.5 Mesa 24.1.0", fullGl, lowSys);
            check(soft.gpuClass() == HardwareCapabilityProfile.GpuClass.SOFTWARE
                && soft.decision("nvidia_persistent_storage").tier() == HardwareCapabilityProfile.FeatureTier.KNOWN_INCOMPATIBLE
                && soft.decision("gpu_instancing").tier() == HardwareCapabilityProfile.FeatureTier.UNSUPPORTED_FALLBACK, "llvmpipe");
            var dx12 = HardwareCapabilityProfile.evaluate("Microsoft Corporation", "D3D12 (Qualcomm Adreno)", "4.6 Mesa 24.0.0", fullGl, midSys);
            check(dx12.gpuClass() == HardwareCapabilityProfile.GpuClass.GL_ON_DX12
                && dx12.decision("nvidia_persistent_storage").tier() == HardwareCapabilityProfile.FeatureTier.KNOWN_INCOMPATIBLE, "dx12");

            // Low-core parallel worldgen cap protects 2-4 core machines and caps integrated contention.
            check(HardwareCapabilityProfile.recommendedParallelWorldgenWorkers(2, false) == 1, "2-core cap");
            check(HardwareCapabilityProfile.recommendedParallelWorldgenWorkers(4, false) == 1, "4-core cap");
            check(HardwareCapabilityProfile.recommendedParallelWorldgenWorkers(8, false) == 2, "8-core cap");
            check(HardwareCapabilityProfile.recommendedParallelWorldgenWorkers(12, false) == 3, "12-core cap");
            // Capability-based storage check blocks conflicting render backends and non-Windows OSes.
            check(capabilityCheck(false, true, false, "Windows 11", "26.3", "0.9.2+mc26.3", List.of("fclient", "sodium", "modmenu")).isEmpty(), "benign mod allowed");
            check(capabilityCheck(false, true, false, "Windows 10", "26.3", "0.9.2+mc26.3", List.of("fclient", "sodium")).isEmpty(), "win10 allowed");
            check(!capabilityCheck(false, true, false, "Windows 11", "26.3", "0.9.2+mc26.3", List.of("fclient", "sodium", "iris")).isEmpty(), "iris blocked");
            check(!capabilityCheck(false, true, false, "Linux", "26.3", "0.9.2+mc26.3", List.of("fclient", "sodium")).isEmpty(), "linux blocked");
        });
        t.finish();
    }
}
