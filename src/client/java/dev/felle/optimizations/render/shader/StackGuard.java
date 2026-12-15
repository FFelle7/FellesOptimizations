package dev.felle.optimizations.render.shader;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import org.lwjgl.system.JNI;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.Platform;
import org.lwjgl.system.windows.WinBase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static org.lwjgl.system.MemoryUtil.memGetAddress;
import static org.lwjgl.system.MemoryUtil.memGetInt;
import static org.lwjgl.system.MemoryUtil.memPutInt;

/**
 * Conservative Windows stack-guard guarantee for threads crossing native/FFM boundaries
 * (shaderc, SPIRV-Cross, SDL, OpenGL callbacks).
 *
 * <p>Root cause (verified with standalone OpenJDK 25 + LWJGL 3.4.3 reproduction):
 * Native libraries such as {@code shaderc.dll} grow the stack down to ~104 KiB using C++
 * {@code __chkstk}, leaving Windows' default 12 KiB {@code PAGE_GUARD} region directly below SP.
 * When shaderc then invokes a C1-compiled Java FFM include upcall, C1 emits a single
 * {@code mov [rsp - 32 KiB], eax} ({@code StackShadowPages = 8}) stack bang that leaps completely
 * over the 12 KiB {@code PAGE_GUARD} into {@code MEM_RESERVE}. HotSpot's Windows exception handler
 * catches the resulting first-chance {@code 0xC0000005} and commits the span with plain
 * {@code PAGE_READWRITE}, overwriting {@code PAGE_GUARD} and leaving {@code TEB->StackLimit}
 * frozen at ~104 KiB above SP. Subsequent stack growth crashes silently with {@code 0xC0000005}
 * (no {@code hs_err}), while subsequent MSVC {@code __chkstk} probes start at the stale
 * {@code TEB->StackLimit} and zero live stack frames, causing {@code 0xC0000409} (/GS),
 * null-pointer faults, and thread-arena heap corruption ({@code 0xC0000374}).
 *
 * <p>Architectural fix: call Microsoft's documented Win32 API {@code SetThreadStackGuarantee}
 * once per OS thread (default 64 KiB, producing a 68 KiB OS {@code PAGE_GUARD} region > 32 KiB
 * {@code StackShadowPages}). This requires zero {@code VirtualAlloc} calls, zero raw writes to
 * thread-stack memory, zero wasted committed RAM, and protects any stack depth across x64 and
 * ARM64 (including CET shadow stacks). If {@code SetThreadStackGuarantee} is unavailable or fails
 * (e.g. under a compatibility layer), a pure-Java recursive warmup is used as a safe fallback.
 */
public final class StackGuard {
    private static final Logger LOG = LoggerFactory.getLogger("FellesOptimizations/StackGuard");
    private static final int MEM_COMMIT = 0x1000, PAGE_GUARD = 0x100;
    private static final long PAGE = 4096L;
    private static final int LOGGED = 8;

    /** Default stack guarantee (64 KiB -> 68 KiB OS PAGE_GUARD, safely > 32 KiB StackShadowPages). */
    private static final int REQUESTED_GUARANTEE_BYTES = (int) Math.max(48L * 1024L,
            Math.min(128L * 1024L, Long.getLong("fellesopt.stackGuard.guaranteeKiB", 64L) * 1024L));
    private static final long RESERVE_MARGIN_DIVISOR = 8L;

    private static final long LIMITS, QUERY, SET_GUARANTEE;
    private static final boolean ENABLED;
    private static final boolean VERIFY_ALWAYS = Boolean.getBoolean("fellesopt.stackGuard.verify");

    private static final LongAdder checks = new LongAdder();
    private static final LongAdder missing = new LongAdder();
    private static final LongAdder failures = new LongAdder();
    private static final LongAdder guaranteedThreads = new LongAdder();
    private static final LongAdder fallbackWarms = new LongAdder();
    private static final AtomicLong deepest = new AtomicLong();
    private static final AtomicLong observedGuardBytes = new AtomicLong();
    private static volatile String lastMissing = "";
    private static volatile long pureJavaSink;

    private static final class ThreadState {
        boolean configured;
        boolean verifiedAfterNative;
    }

    private static final ThreadLocal<ThreadState> STATE = ThreadLocal.withInitial(ThreadState::new);

    static {
        long limits = 0L, query = 0L, setGuarantee = 0L;
        boolean enabled = false;
        try {
            if (Platform.get() == Platform.WINDOWS
                    && Boolean.parseBoolean(System.getProperty("fellesopt.stackGuard", "true"))) {
                long kernel32 = WinBase.GetModuleHandle(null, "kernel32.dll");
                if (kernel32 != 0L) {
                    limits = WinBase.GetProcAddress(null, kernel32, "GetCurrentThreadStackLimits");
                    query = WinBase.GetProcAddress(null, kernel32, "VirtualQuery");
                    setGuarantee = WinBase.GetProcAddress(null, kernel32, "SetThreadStackGuarantee");
                    enabled = setGuarantee != 0L || (limits != 0L && query != 0L);
                    // Resolve every downcall at shallow depth during class init, never inside an upcall.
                    if (setGuarantee != 0L) {
                        try (MemoryStack stack = MemoryStack.stackPush()) {
                            long zero = stack.nmalloc(4, 4);
                            memPutInt(zero, 0);
                            JNI.callPI(zero, setGuarantee); // Query current guarantee without mutating
                        }
                    }
                    if (query != 0L) {
                        JNI.callPPPP(0L, 0L, 0L, query);
                    }
                    if (limits != 0L) {
                        try (MemoryStack stack = MemoryStack.stackPush()) {
                            long bounds = stack.nmalloc(8, 16);
                            JNI.callPPV(bounds, bounds + 8, limits);
                        }
                    }
                }
            }
        } catch (Throwable error) {
            LOG.warn("Stack guard guarantee unavailable", error);
            enabled = false;
        }
        LIMITS = limits;
        QUERY = query;
        SET_GUARANTEE = setGuarantee;
        ENABLED = enabled;
    }

    private StackGuard() {}

    public static boolean enabled() { return ENABLED; }

    /**
     * Ensure the calling OS thread has an enlarged Windows {@code PAGE_GUARD} region (64 KiB
     * guarantee -> 68 KiB guard) before crossing native/FFM boundaries. Fast-paths to a single
     * {@code ThreadLocal} check after the thread is configured once. Never throws.
     */
    public static void prepare(String stage) {
        if (!ENABLED) return;
        ThreadState state = STATE.get();
        if (state.configured) {
            if (VERIFY_ALWAYS) inspectReadOnly(stage);
            return;
        }
        state.configured = true;
        boolean ok = applyGuarantee();
        if (!ok) {
            fallbackPureJavaWarm();
        }
        inspectReadOnly(stage);
    }

    /**
     * Read-only diagnostic check of the calling thread's stack guard page. Runs once after the
     * first native call on each thread (or every call with {@code -Dfellesopt.stackGuard.verify=true})
     * so health diagnostics confirm the guard page remained intact with near-zero overhead.
     */
    public static void check(String stage) {
        if (!ENABLED) return;
        ThreadState state = STATE.get();
        if (!VERIFY_ALWAYS && state.verifiedAfterNative) return;
        state.verifiedAfterNative = true;
        inspectReadOnly(stage);
    }

    private static boolean applyGuarantee() {
        if (SET_GUARANTEE == 0L) return false;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            int target = REQUESTED_GUARANTEE_BYTES;
            if (LIMITS != 0L) {
                long bounds = stack.nmalloc(8, 16);
                JNI.callPPV(bounds, bounds + 8, LIMITS);
                long low = memGetAddress(bounds), high = memGetAddress(bounds + 8);
                if (low != 0L && high > low) {
                    long reserve = high - low;
                    long cap = Math.max(40L * 1024L, (reserve / RESERVE_MARGIN_DIVISOR) & -PAGE);
                    target = (int) Math.min(target, cap);
                }
            }
            long arg = stack.nmalloc(4, 4);
            memPutInt(arg, 0);
            // Query existing guarantee; never shrink an already-larger guarantee.
            if (JNI.callPI(arg, SET_GUARANTEE) != 0) {
                int existing = memGetInt(arg);
                if (existing >= target) {
                    guaranteedThreads.increment();
                    return true;
                }
            }
            memPutInt(arg, target);
            int ok = JNI.callPI(arg, SET_GUARANTEE);
            if (ok != 0) {
                guaranteedThreads.increment();
                return true;
            }
            failures.increment();
            return false;
        } catch (Throwable error) {
            failures.increment();
            return false;
        }
    }

    /**
     * Pure-Java recursive stack warmup fallback if {@code SetThreadStackGuarantee} is unavailable.
     * Uses small frames (< 512 B) so HotSpot's own stack bangs step through Windows' 12 KiB
     * guard region page-by-page without ever calling {@code VirtualAlloc} or writing raw memory.
     */
    private static void fallbackPureJavaWarm() {
        fallbackWarms.increment();
        try {
            warmJavaStack(1200, 1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L);
        } catch (StackOverflowError ignored) {
            // Small custom -Xss: whatever depth was safely reachable is now committed cleanly.
        }
    }

    private static long warmJavaStack(int frames, long a, long b, long c, long d, long e, long f, long g, long h) {
        if (frames <= 0) {
            long value = a ^ b ^ c ^ d ^ e ^ f ^ g ^ h;
            pureJavaSink = value;
            return value;
        }
        return warmJavaStack(frames - 1, a + 1L, b + frames, c ^ a, d + b, e ^ c, f + d, g ^ e, h + f) + a;
    }

    /** Read-only VirtualQuery inspection: never allocates, protects, or writes thread stack memory. */
    private static void inspectReadOnly(String stage) {
        if (LIMITS == 0L || QUERY == 0L) return;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            checks.increment();
            long bounds = stack.nmalloc(8, 16), info = stack.nmalloc(16, 48);
            JNI.callPPV(bounds, bounds + 8, LIMITS);
            long low = memGetAddress(bounds), high = memGetAddress(bounds + 8);
            if (low == 0L || high <= low) return;

            long address = low, belowSize = 0L, bottom = high;
            int belowState = 0, belowProtect = 0;
            for (int regions = 0; regions < 32 && address < high; regions++) {
                if (JNI.callPPPP(address, info, 48L, QUERY) == 0) return;
                long size = memGetAddress(info + 24);
                int state = memGetInt(info + 32), protect = memGetInt(info + 36);
                if (size <= 0L) return;
                if (address + size >= high) {
                    if (state != MEM_COMMIT || (protect & PAGE_GUARD) != 0) return;
                    bottom = address;
                    break;
                }
                belowState = state;
                belowProtect = protect;
                belowSize = size;
                address += size;
            }
            if (bottom == high) return;
            deepest.accumulateAndGet(high - bottom, Math::max);
            boolean guarded = belowState == MEM_COMMIT && (belowProtect & PAGE_GUARD) != 0;
            if (guarded) {
                observedGuardBytes.accumulateAndGet(belowSize, Math::max);
                return;
            }
            missing.increment();
            String thread = Thread.currentThread().getName();
            lastMissing = thread + " @ " + stage;
            if (missing.sum() <= LOGGED) {
                LOG.error("OS stack guard page missing on thread '{}' at {} (committed {} KiB of {} KiB reserved).",
                        thread, stage, (high - bottom) >> 10, (high - low) >> 10);
            }
        } catch (Throwable error) {
            failures.increment();
        }
    }

    public static Map<String, Object> health() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("enabled", ENABLED);
        out.put("mode", SET_GUARANTEE != 0L ? "SetThreadStackGuarantee" : "pureJavaFallback");
        out.put("guaranteeBytes", REQUESTED_GUARANTEE_BYTES);
        out.put("guaranteedThreads", guaranteedThreads.sum());
        out.put("fallbackWarms", fallbackWarms.sum());
        out.put("observedGuardBytes", observedGuardBytes.get());
        out.put("checks", checks.sum());
        out.put("missing", missing.sum());
        out.put("restored", 0L);
        out.put("queryFailures", failures.sum());
        out.put("deepestCommittedBytes", deepest.get());
        out.put("precommittedBytes", 0L);
        out.put("lastMissing", lastMissing);
        return out;
    }
}
