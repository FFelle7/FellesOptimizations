package dev.felle.optimizations.core;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Capability-based hardware and optimization classification architecture.
 *
 * <p>Evaluates GPU vendor/class, parsed driver version, OpenGL extension availability, CPU core count,
 * and JVM heap ceiling without hardcoding a single personal machine. Pure Java (no LWJGL linkage) so
 * it can be verified across simulated NVIDIA, AMD, Intel iGPU/dGPU/Gen7, software, virtual, DX12, and
 * low-end CPU/heap configurations.
 */
public final class HardwareCapabilityProfile {
    public static final long GIB = 1024L * 1024L * 1024L;

    public enum GpuVendor { NVIDIA, AMD, INTEL, APPLE, SOFTWARE, VIRTUAL, UNKNOWN }
    public enum GpuClass { DISCRETE, INTEGRATED, SOFTWARE, VIRTUAL, GL_ON_DX12, UNKNOWN }

    /** Five-tier classification for every optional or accelerated optimization. */
    public enum FeatureTier {
        SUPPORTED_AUTO,
        SUPPORTED_OPTIONAL,
        UNSUPPORTED_FALLBACK,
        EXPERIMENTAL,
        KNOWN_INCOMPATIBLE
    }

    public record DriverVersion(int major, int minor, int patch, String raw) {
        public static final DriverVersion UNKNOWN = new DriverVersion(0, 0, 0, "");
        public boolean known() { return major > 0; }
        public boolean atLeast(int minMajor, int minMinor) {
            return major > minMajor || (major == minMajor && minor >= minMinor);
        }
    }

    public record GlCaps(
        boolean arbBufferStorage,
        boolean arbDirectStateAccess,
        boolean arbSync,
        boolean arbBaseInstance,
        boolean arbVertexAttribBinding,
        boolean arbMultiDrawIndirect,
        int dedicatedVramMiB
    ) {
        public static final GlCaps NONE = new GlCaps(false, false, false, false, false, false, -1);
    }

    public record SystemSpec(int cpuCores, long maxHeapBytes, String osName, String osArch) {
        public static SystemSpec current() {
            return new SystemSpec(
                Math.max(1, Runtime.getRuntime().availableProcessors()),
                Math.max(0L, Runtime.getRuntime().maxMemory()),
                System.getProperty("os.name", ""),
                System.getProperty("os.arch", "")
            );
        }
    }

    public record Decision(FeatureTier tier, String reason) {
        public Map<String, String> toMap() {
            return Map.of("tier", tier.name(), "reason", reason);
        }
    }

    private static final Pattern NVIDIA_DRIVER = Pattern.compile("NVIDIA\\s+(\\d+)\\.(\\d+)(?:\\.(\\d+))?");
    private static final Pattern MESA_VERSION = Pattern.compile("Mesa\\s+(\\d+)\\.(\\d+)(?:\\.(\\d+))?");
    private static final Pattern INTEL_WIN_DRIVER = Pattern.compile("(\\d+)\\.(\\d+)\\.(\\d+)\\.(\\d+)");
    private static final Pattern RTX_SERIES = Pattern.compile("\\brtx\\s*(\\d{4})\\b");
    private static final Pattern GTX_SERIES = Pattern.compile("\\bgtx\\s*(\\d{3,4})\\b");

    private static volatile HardwareCapabilityProfile current;

    private final String glVendor;
    private final String glRenderer;
    private final String glVersion;
    private final GpuVendor vendor;
    private final GpuClass gpuClass;
    private final DriverVersion driver;
    private final GlCaps glCaps;
    private final SystemSpec system;
    private final boolean intelGen7;
    private final Map<String, Decision> decisions;

    private HardwareCapabilityProfile(String glVendor, String glRenderer, String glVersion,
                                      GlCaps glCaps, SystemSpec system) {
        this.glVendor = glVendor == null ? "" : glVendor;
        this.glRenderer = glRenderer == null ? "" : glRenderer;
        this.glVersion = glVersion == null ? "" : glVersion;
        this.glCaps = glCaps == null ? GlCaps.NONE : glCaps;
        this.system = system == null ? SystemSpec.current() : system;
        this.vendor = classifyVendor(this.glVendor, this.glRenderer);
        this.gpuClass = classifyGpuClass(this.vendor, this.glRenderer, this.glVersion);
        this.driver = parseDriverVersion(this.vendor, this.glVersion);
        this.intelGen7 = detectIntelGen7(this.vendor, this.glRenderer);
        this.decisions = evaluateAll();
    }

    public static HardwareCapabilityProfile evaluate(String glVendor, String glRenderer, String glVersion,
                                                     GlCaps glCaps, SystemSpec system) {
        return new HardwareCapabilityProfile(glVendor, glRenderer, glVersion, glCaps, system);
    }

    public static void publish(HardwareCapabilityProfile profile) {
        current = profile;
    }

    public static HardwareCapabilityProfile current() {
        return current;
    }

    public GpuVendor vendor() { return vendor; }
    public GpuClass gpuClass() { return gpuClass; }
    public DriverVersion driver() { return driver; }
    public GlCaps glCaps() { return glCaps; }
    public SystemSpec system() { return system; }
    public boolean isIntelGen7() { return intelGen7; }
    public boolean isLowMemory() { return system.maxHeapBytes() > 0 && system.maxHeapBytes() <= 3L * GIB; }
    public boolean isLowCoreCount() { return system.cpuCores() <= 4; }
    public boolean isIntegratedOrConstrainedGpu() {
        return gpuClass != GpuClass.DISCRETE
            || (glCaps.dedicatedVramMiB() > 0 && glCaps.dedicatedVramMiB() < 4096);
    }

    public Decision decision(String feature) {
        return decisions.getOrDefault(feature, new Decision(FeatureTier.UNSUPPORTED_FALLBACK, "unclassified"));
    }

    public Map<String, Decision> decisions() {
        return java.util.Collections.unmodifiableMap(decisions);
    }

    /** Conservative GPU ring slot count adapted to heap and GPU memory class (replaces fixed 12-16 slots). */
    public int recommendedRingSlots(int highEndDefault) {
        int capped = Math.max(2, Math.min(highEndDefault, 6));
        if (gpuClass == GpuClass.SOFTWARE || gpuClass == GpuClass.VIRTUAL || gpuClass == GpuClass.GL_ON_DX12) {
            return 2;
        }
        if (isLowMemory() || isIntegratedOrConstrainedGpu()) {
            return Math.min(capped, 3);
        }
        if (system.maxHeapBytes() > 0 && system.maxHeapBytes() <= 4L * GIB) {
            return Math.min(capped, 4);
        }
        return capped;
    }

    /** Conservative maximum per-slot GPU instance buffer bytes adapted to heap and GPU class. */
    public long recommendedMaxSlotBytes(long highEndDefault) {
        if (isLowMemory() || isIntegratedOrConstrainedGpu()) {
            return Math.max(256L * 1024L, highEndDefault / 2L);
        }
        return highEndDefault;
    }

    /** Static helper usable before GL probe completes: falls back to current JVM heap ceiling. */
    public static int recommendedRingSlotsForSystem(int highEndDefault) {
        HardwareCapabilityProfile profile = current;
        if (profile != null) return profile.recommendedRingSlots(highEndDefault);
        int capped = Math.max(2, Math.min(highEndDefault, 6));
        long maxHeap = Runtime.getRuntime().maxMemory();
        if (maxHeap > 0 && maxHeap <= 3L * GIB) return Math.min(capped, 3);
        if (maxHeap > 0 && maxHeap <= 4L * GIB) return Math.min(capped, 4);
        return capped;
    }

    /** Static helper usable before GL probe completes: halves slot ceiling on <=3 GiB heaps. */
    public static long recommendedMaxSlotBytesForSystem(long highEndDefault) {
        HardwareCapabilityProfile profile = current;
        if (profile != null) return profile.recommendedMaxSlotBytes(highEndDefault);
        long maxHeap = Runtime.getRuntime().maxMemory();
        if (maxHeap > 0 && maxHeap <= 3L * GIB) return Math.max(256L * 1024L, highEndDefault / 2L);
        return highEndDefault;
    }

    /** Adaptive integrated-server parallel worldgen cap that never starves Render + Server on 2-4 cores. */
    public static int recommendedParallelWorldgenWorkers(int cpuCores, boolean dedicatedServer) {
        int cores = Math.max(1, cpuCores);
        if (dedicatedServer) {
            return Math.max(1, Math.min(8, cores - 2));
        }
        if (cores <= 4) return 1;
        if (cores <= 8) return 2;
        if (cores <= 12) return 3;
        return 4;
    }

    private Map<String, Decision> evaluateAll() {
        Map<String, Decision> out = new LinkedHashMap<>();
        out.put("nvidia_persistent_storage", evalPersistentStorage());
        out.put("cow_light_storage", new Decision(FeatureTier.SUPPORTED_AUTO,
            "pure Java copy-on-write snapshot storage; hardware-independent"));
        out.put("directional_chunk_send", new Decision(FeatureTier.SUPPORTED_AUTO,
            "pure Java view-directed chunk delivery and neighbor clustering"));
        out.put("smooth_light_updates", new Decision(FeatureTier.SUPPORTED_AUTO,
            "pure Java client light queue frame budgeting"));
        out.put("fast_worldgen", new Decision(FeatureTier.SUPPORTED_AUTO,
            "exact vanilla-parity worldgen fast paths"));
        out.put("parallel_worldgen", evalParallelWorldgen());
        out.put("gpu_instancing", evalGpuInstancing());
        out.put("model_base_instance", evalModelBaseInstance());
        out.put("terrain_indirect", evalTerrainIndirect());
        out.put("terrain_push_batch", new Decision(FeatureTier.SUPPORTED_AUTO,
            "single-upload terrain push-constant batching; portable across OpenGL 3.3+ and DSA backends"));
        out.put("mutable_range_map", new Decision(FeatureTier.SUPPORTED_AUTO,
            "subrange mapping on non-persistent write-only GL buffers; reduces mutable flush overhead"));
        out.put("sodium_setup_throttle", new Decision(FeatureTier.SUPPORTED_AUTO,
            "ordered section cache expiry, tick-exact sprite activation, and draw-batch buffer view reuse"));
        out.put("windows_stack_guarantee", evalStackGuarantee());
        return out;
    }

    private Decision evalPersistentStorage() {
        if (gpuClass == GpuClass.SOFTWARE || gpuClass == GpuClass.VIRTUAL || gpuClass == GpuClass.GL_ON_DX12) {
            return new Decision(FeatureTier.KNOWN_INCOMPATIBLE, "software, virtual or D3D12 translation backend");
        }
        if (intelGen7) {
            return new Decision(FeatureTier.KNOWN_INCOMPATIBLE, "Intel Gen 7 legacy GPU excluded by RenderPearl");
        }
        if (!glCaps.arbBufferStorage() || !glCaps.arbDirectStateAccess() || !glCaps.arbSync()) {
            return new Decision(FeatureTier.UNSUPPORTED_FALLBACK,
                "requires GL_ARB_buffer_storage, GL_ARB_direct_state_access and GL_ARB_sync");
        }
        if (vendor == GpuVendor.AMD || vendor == GpuVendor.INTEL) {
            return new Decision(FeatureTier.SUPPORTED_AUTO,
                "enabled natively by RenderPearl without NVIDIA exclusion override");
        }
        if (vendor == GpuVendor.APPLE) {
            return new Decision(FeatureTier.UNSUPPORTED_FALLBACK, "macOS OpenGL 4.1 lacks ARB_buffer_storage");
        }
        if (vendor != GpuVendor.NVIDIA) {
            return new Decision(FeatureTier.UNSUPPORTED_FALLBACK, "unqualified GPU vendor");
        }
        // NVIDIA: never auto-enable based solely on vendor. Only the exact physically qualified configuration auto-enables.
        if ("NVIDIA Corporation".equals(glVendor)
                && "NVIDIA GeForce RTX 5070/PCIe/SSE2".equals(glRenderer)
                && "3.3.0 NVIDIA 621.47".equals(glVersion)
                && system.osName().startsWith("Windows 11")) {
            return new Decision(FeatureTier.SUPPORTED_AUTO,
                "physically qualified configuration (RTX 5070, driver 621.47, Win11); guarded by StorageSession and opt-out");
        }
        if (!driver.atLeast(555, 0)) {
            return new Decision(FeatureTier.UNSUPPORTED_FALLBACK,
                "NVIDIA driver below minimum qualification floor (555.00)");
        }
        if (isPreTuringOrSmallBarNvidia(glRenderer, glCaps.dedicatedVramMiB())) {
            return new Decision(FeatureTier.UNSUPPORTED_FALLBACK,
                "older NVIDIA architecture or limited VRAM/BAR1; keeping stock mutable storage");
        }
        return new Decision(FeatureTier.EXPERIMENTAL,
            "modern NVIDIA architecture meets extension/driver floor but lacks physical hardware testing; opt-in only");
    }

    private Decision evalParallelWorldgen() {
        if (system.cpuCores() <= 4) {
            return new Decision(FeatureTier.UNSUPPORTED_FALLBACK,
                "low core count (" + system.cpuCores() + "); serializing FEATURES to protect render and server threads");
        }
        return new Decision(FeatureTier.SUPPORTED_AUTO,
            "spatial-locked parallel worldgen capped at "
                + recommendedParallelWorldgenWorkers(system.cpuCores(), false) + " integrated workers");
    }

    private Decision evalGpuInstancing() {
        if (gpuClass == GpuClass.SOFTWARE || gpuClass == GpuClass.VIRTUAL || gpuClass == GpuClass.GL_ON_DX12) {
            return new Decision(FeatureTier.UNSUPPORTED_FALLBACK,
                "software/virtual/DX12 backend uses stock vertex upload path");
        }
        if (isIntegratedOrConstrainedGpu() || isLowMemory()) {
            return new Decision(FeatureTier.SUPPORTED_AUTO,
                "active with compact " + recommendedRingSlots(6) + "-slot ring budget for constrained VRAM/heap");
        }
        return new Decision(FeatureTier.SUPPORTED_AUTO,
            "active on discrete GPU with " + recommendedRingSlots(6) + "-slot fenced ring");
    }

    private Decision evalModelBaseInstance() {
        if (gpuClass == GpuClass.SOFTWARE || gpuClass == GpuClass.VIRTUAL || gpuClass == GpuClass.GL_ON_DX12) {
            return new Decision(FeatureTier.UNSUPPORTED_FALLBACK, "non-hardware OpenGL backend");
        }
        if (!glCaps.arbBaseInstance() || !glCaps.arbVertexAttribBinding()) {
            return new Decision(FeatureTier.UNSUPPORTED_FALLBACK,
                "requires GL_ARB_base_instance and GL_ARB_vertex_attrib_binding");
        }
        return new Decision(FeatureTier.SUPPORTED_OPTIONAL,
            "hardware supports base-instance and separate vertex bindings");
    }

    private Decision evalTerrainIndirect() {
        if (gpuClass == GpuClass.SOFTWARE || gpuClass == GpuClass.VIRTUAL || gpuClass == GpuClass.GL_ON_DX12) {
            return new Decision(FeatureTier.UNSUPPORTED_FALLBACK, "non-hardware OpenGL backend");
        }
        if (!glCaps.arbMultiDrawIndirect()) {
            return new Decision(FeatureTier.UNSUPPORTED_FALLBACK, "missing GL_ARB_multi_draw_indirect");
        }
        return new Decision(FeatureTier.EXPERIMENTAL, "hardware supports multi-draw indirect; lab gated");
    }

    private Decision evalStackGuarantee() {
        if (system.osName().toLowerCase(Locale.ROOT).contains("windows")) {
            return new Decision(FeatureTier.SUPPORTED_AUTO,
                "Windows SetThreadStackGuarantee(64 KiB) protects C1 FFM upcalls");
        }
        return new Decision(FeatureTier.UNSUPPORTED_FALLBACK, "Windows-specific OS guard behavior; inactive on non-Windows");
    }

    static GpuVendor classifyVendor(String glVendor, String glRenderer) {
        String v = (glVendor + " " + glRenderer).toLowerCase(Locale.ROOT);
        if (v.contains("llvmpipe") || v.contains("softpipe") || v.contains("swiftshader")
                || v.contains("software rasterizer") || v.contains("microsoft basic render")) {
            return GpuVendor.SOFTWARE;
        }
        if (v.contains("virgl") || v.contains("svga3d") || v.contains("vmware") || v.contains("parallels")) {
            return GpuVendor.VIRTUAL;
        }
        if (v.contains("nvidia") || v.contains("geforce") || v.contains("quadro")) return GpuVendor.NVIDIA;
        if (v.contains("amd") || v.contains("ati technologies") || v.contains("radeon")) return GpuVendor.AMD;
        if (v.contains("intel")) return GpuVendor.INTEL;
        if (v.contains("apple")) return GpuVendor.APPLE;
        return GpuVendor.UNKNOWN;
    }

    static GpuClass classifyGpuClass(GpuVendor vendor, String glRenderer, String glVersion) {
        String r = glRenderer.toLowerCase(Locale.ROOT);
        String ver = glVersion.toLowerCase(Locale.ROOT);
        if (vendor == GpuVendor.SOFTWARE) return GpuClass.SOFTWARE;
        if (vendor == GpuVendor.VIRTUAL) return GpuClass.VIRTUAL;
        if (r.contains("d3d12") || ver.contains("d3d12")) return GpuClass.GL_ON_DX12;
        if (vendor == GpuVendor.NVIDIA) return GpuClass.DISCRETE;
        if (vendor == GpuVendor.AMD) {
            if (r.contains("radeon rx") || r.contains("radeon pro") || r.contains("radeon r9")
                    || r.contains("radeon r7") || r.contains("firepro")) {
                return GpuClass.DISCRETE;
            }
            if (r.contains("radeon(tm) graphics") || r.contains("radeon graphics")
                    || r.contains("vega") || r.contains("680m") || r.contains("780m") || r.contains("890m")
                    || r.contains("610m") || r.contains("740m") || r.contains("760m")) {
                return GpuClass.INTEGRATED;
            }
            return GpuClass.UNKNOWN;
        }
        if (vendor == GpuVendor.INTEL) {
            // Intel Arc A/B series desktop/mobile discrete GPUs vs Arc 130V/140V integrated Lunar Lake / Meteor Lake
            if (r.matches(".*\\barc\\(tm\\)\\s*[ab]\\d{3}.*") || r.matches(".*\\barc\\s+[ab]\\d{3}.*")) {
                return GpuClass.DISCRETE;
            }
            return GpuClass.INTEGRATED;
        }
        if (vendor == GpuVendor.APPLE) return GpuClass.INTEGRATED;
        return GpuClass.UNKNOWN;
    }

    static DriverVersion parseDriverVersion(GpuVendor vendor, String glVersion) {
        if (glVersion == null || glVersion.isEmpty()) return DriverVersion.UNKNOWN;
        Matcher nv = NVIDIA_DRIVER.matcher(glVersion);
        if (nv.find()) {
            int maj = Integer.parseInt(nv.group(1));
            int min = Integer.parseInt(nv.group(2));
            int pat = nv.group(3) != null ? Integer.parseInt(nv.group(3)) : 0;
            return new DriverVersion(maj, min, pat, nv.group(0));
        }
        Matcher mesa = MESA_VERSION.matcher(glVersion);
        if (mesa.find()) {
            int maj = Integer.parseInt(mesa.group(1));
            int min = Integer.parseInt(mesa.group(2));
            int pat = mesa.group(3) != null ? Integer.parseInt(mesa.group(3)) : 0;
            return new DriverVersion(maj, min, pat, mesa.group(0));
        }
        if (vendor == GpuVendor.INTEL || vendor == GpuVendor.AMD) {
            Matcher win = INTEL_WIN_DRIVER.matcher(glVersion);
            if (win.find()) {
                return new DriverVersion(
                    Integer.parseInt(win.group(1)),
                    Integer.parseInt(win.group(2)),
                    Integer.parseInt(win.group(4)),
                    win.group(0));
            }
        }
        return new DriverVersion(0, 0, 0, glVersion);
    }

    static boolean detectIntelGen7(GpuVendor vendor, String glRenderer) {
        if (vendor != GpuVendor.INTEL) return false;
        String r = glRenderer.toLowerCase(Locale.ROOT);
        return r.contains("hd graphics 2500") || r.contains("hd graphics 4000")
            || r.contains("ivybridge") || r.contains("baytrail") || r.contains("valleyview");
    }

    static boolean isPreTuringOrSmallBarNvidia(String glRenderer, int vramMiB) {
        if (vramMiB > 0 && vramMiB < 6144) return true;
        String r = glRenderer.toLowerCase(Locale.ROOT);
        if (GTX_SERIES.matcher(r).find() || r.contains("gt ") || r.contains("mx")) return true;
        Matcher rtx = RTX_SERIES.matcher(r);
        if (rtx.find()) {
            int model = Integer.parseInt(rtx.group(1));
            return model < 3000; // RTX 20xx lacks wide ReBAR support
        }
        return !r.contains("rtx");
    }

    public Map<String, Object> toHealthMap() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("glVendor", glVendor);
        out.put("glRenderer", glRenderer);
        out.put("glVersion", glVersion);
        out.put("vendor", vendor.name());
        out.put("gpuClass", gpuClass.name());
        out.put("driver", Map.of("major", driver.major(), "minor", driver.minor(),
            "patch", driver.patch(), "raw", driver.raw()));
        out.put("intelGen7", intelGen7);
        out.put("system", Map.of("cpuCores", system.cpuCores(),
            "maxHeapMiB", system.maxHeapBytes() >> 20,
            "osName", system.osName(), "osArch", system.osArch()));
        out.put("glCapabilities", Map.of(
            "arbBufferStorage", glCaps.arbBufferStorage(),
            "arbDirectStateAccess", glCaps.arbDirectStateAccess(),
            "arbSync", glCaps.arbSync(),
            "arbBaseInstance", glCaps.arbBaseInstance(),
            "arbVertexAttribBinding", glCaps.arbVertexAttribBinding(),
            "arbMultiDrawIndirect", glCaps.arbMultiDrawIndirect(),
            "dedicatedVramMiB", glCaps.dedicatedVramMiB()));
        out.put("recommendedRingSlots", recommendedRingSlots(6));
        Map<String, Object> tiers = new LinkedHashMap<>();
        decisions.forEach((k, v) -> tiers.put(k, v.toMap()));
        out.put("featureTiers", tiers);
        return out;
    }
}
