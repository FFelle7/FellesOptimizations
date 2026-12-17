package dev.felle.optimizations.servertest;

import static java.lang.constant.ConstantDescs.*;

import dev.felle.optimizations.core.Boot;
import dev.felle.optimizations.sim.worldgen.WorldgenOptimizations;
import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeBuilder;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.util.Mth;
import net.minecraft.world.level.levelgen.densityfunction.DensityBuffer;
import net.minecraft.world.level.levelgen.densityfunction.DensitySampler;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;
import net.minecraft.world.level.levelgen.densityfunction.ScopedDensityBuffer;
import net.minecraft.world.level.levelgen.densityfunction.op.BinaryFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.ClampFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.UnaryFunction;

/**
 * Development experiment. Fuse adjacent pure pointwise passes after vanilla has chosen its
 * samplers, cache ids, interpolation and coordinate systems. Never duplicate a leaf evaluation.
 * A kernel belongs to one compiled sampler and dies with it. No static graph or class cache.
 */
public final class DensityProgram implements DensitySampler {
    public static final boolean ENABLED = Boolean.getBoolean("fellesopt.testDensityCompiler");
    static final boolean AUDIT = Boolean.getBoolean("fellesopt.testDensityAudit");
    static final boolean THROUGHPUT = Boolean.getBoolean("fellesopt.testDensityThroughput");

    // Bound only around the fixture's synchronous work. Never change worker or server-wide flags.
    static final class FillSample {
        static final ScopedValue<FillSample> CURRENT = ScopedValue.newInstance();
        final boolean compiled;
        long intercepts, wrappers, calls, values, merged, passesAvoided;

        FillSample(boolean compiled) { this.compiled = compiled; }
    }

    static final LongAdder AUDIT_CALLS = new LongAdder(), AUDIT_VALUES = new LongAdder(), AUDIT_FAILURES = new LongAdder();
    private static final int LIMIT = 512;
    private static final AtomicInteger ATTEMPTS = new AtomicInteger();
    // Weak class identities track active kernels across reloads. No graph, lookup,
    // sampler, method handle or world is retained. Capacity is reserved before
    // emitting bytecode and held until the hidden class itself is collectible.
    private static final ReferenceQueue<Class<?>> RETIRED = new ReferenceQueue<>();
    private static final HashSet<WeakReference<Class<?>>> LIVE = new HashSet<>();
    private static int reservations, peak;
    private static long retired, refused;
    private static volatile boolean saturated;
    private static final int FAILURE_LIMIT = 16;
    private static final LongAdder BYTES = new LongAdder(), COMPILE_NS = new LongAdder(), FAILURES = new LongAdder();
    private static final LongAdder PLANS = new LongAdder(), PLAN_NS = new LongAdder(), FALLBACKS = new LongAdder();
    static final LongAdder CALLS = new LongAdder(), PASSES_SAVED = new LongAdder(), VALUES = new LongAdder();
    static final LongAdder MERGED = new LongAdder();
    private static final ClassDesc BUFFER = ClassDesc.of(DensityBuffer.class.getName());
    private static final ClassDesc PROGRAM = ClassDesc.of(DensityProgram.class.getName());
    private static final MethodTypeDesc UNARY = MethodTypeDesc.of(CD_float, CD_float);
    private final DensitySampler vanilla, input, right;
    private volatile MethodHandle kernel;
    private volatile boolean failed;
    // Drop the compiler's intermediate representation after a successful or failed one-shot compilation.
    private Step[] pending;
    private final int length;

    private DensityProgram(DensitySampler vanilla, DensitySampler input, DensitySampler right, Step[] steps) {
        this.vanilla = vanilla;
        this.input = input;
        this.right = right;
        this.pending = steps;
        this.length = steps.length;
    }

    private enum Op { ADD, MUL, RSUB, RDIV, MIN, MAX, SQRT, SQUARE, CUBE, ABS, NEGATE, CLAMP, LEAKY, SQUEEZE,
                      JOIN_ADD, JOIN_MUL, JOIN_DIV, JOIN_MIN, JOIN_MAX }
    private record Step(Op op, float a, float b) {
        Step(Op op) { this(op, 0, 0); }

        void emit(CodeBuilder code) {
            switch (op) {
                case ADD -> code.loadConstant(a).fadd();
                case MUL -> code.loadConstant(a).fmul();
                case RSUB -> code.loadConstant(a).swap().fsub();
                case RDIV -> code.loadConstant(a).swap().fdiv();
                case SQRT -> code.invokestatic(ClassDesc.of(Mth.class.getName()), "sqrt", UNARY);
                case MIN, MAX -> {
                    code.loadConstant(a);
                    extremum(code, op == Op.MIN);
                }
                case JOIN_ADD -> code.fadd();
                case JOIN_MUL -> code.fmul();
                case JOIN_DIV -> code.fdiv();
                case JOIN_MIN, JOIN_MAX -> extremum(code, op == Op.JOIN_MIN);
                case SQUARE -> code.dup().fmul();
                case CUBE -> code.dup().dup().fmul().fmul();
                case ABS -> code.invokestatic(ClassDesc.of("java.lang.Math"), "abs", UNARY);
                case NEGATE -> code.fneg();
                case CLAMP -> code.loadConstant(a).loadConstant(b).invokestatic(ClassDesc.of(Mth.class.getName()),
                    "clamp", MethodTypeDesc.of(CD_float, CD_float, CD_float, CD_float));
                case LEAKY -> code.loadConstant(a).invokestatic(PROGRAM, "leaky", MethodTypeDesc.of(CD_float, CD_float, CD_float));
                case SQUEEZE -> code.invokestatic(PROGRAM, "squeeze", UNARY);
            }
        }

        private static void extremum(CodeBuilder code, boolean min) {
            code.invokestatic(PROGRAM, min ? "volumeMin" : "volumeMax", MethodTypeDesc.of(CD_float, CD_float, CD_float));
        }
    }

    // Volume min/max keep the left value for a NaN comparison or a signed-zero tie.
    public static float volumeMin(float left, float right) { return right < left ? right : left; }
    public static float volumeMax(float left, float right) { return right > left ? right : left; }
    public static float leaky(float x, float factor) { return x > 0 ? x : x * factor; }
    public static float squeeze(float x) {
        float limited = Mth.clamp(x, -1f, 1f);
        return limited / 2f - Mth.cube(limited) / 24f;
    }

    public static DensitySampler compile(DensitySampler root) {
        if (THROUGHPUT && FillSample.CURRENT.isBound()) {
            FillSample sample = FillSample.CURRENT.get();
            sample.intercepts++;
            // Return the unwrapped sampler before the baseline RandomState caches this node.
            if (!sample.compiled) return root;
        }
        if (Boot.safeMode() || FAILURES.sum() >= FAILURE_LIMIT || (saturated && !available())) return root;
        long start = System.nanoTime();
        try {
            return plan(root);
        } finally {
            PLAN_NS.add(System.nanoTime() - start);
        }
    }

    private static DensitySampler plan(DensitySampler root) {
        var steps = new ArrayList<Step>(4);
        DensitySampler node = peel(root, steps);
        // Keep the entire left subtree in its original place. A right sampler may depend on that
        // evaluation or on the same cache/arena. Only fuse the final pure operations of its buffer.
        DensitySampler left = node, right = null;
        Op join = null;
        if (steps.size() < 12) {
            switch (node) {
                case BinaryFunction.AddSampler s -> { left = s.left(); right = s.right(); join = Op.JOIN_ADD; }
                case BinaryFunction.MulSampler s -> { left = s.left(); right = s.right(); join = Op.JOIN_MUL; }
                case BinaryFunction.DivSampler s -> { left = s.left(); right = s.right(); join = Op.JOIN_DIV; }
                case BinaryFunction.MinSampler s -> { left = s.left(); right = s.right(); join = Op.JOIN_MIN; }
                case BinaryFunction.MaxSampler s -> { left = s.left(); right = s.right(); join = Op.JOIN_MAX; }
                default -> { }
            }
        }
        if (join != null) {
            steps.add(new Step(join));
            right = peel(right, steps);
        }
        if (steps.size() < 2) return root;
        for (Step step : steps) if (!Float.isFinite(step.a) || !Float.isFinite(step.b)) return root;
        PLANS.increment();
        return new DensityProgram(root, left, right, steps.reversed().toArray(Step[]::new));
    }

    private static DensitySampler peel(DensitySampler leaf, ArrayList<Step> steps) {
        while (steps.size() < 12) {
            switch (leaf) {
                // Follow our own wrappers during planning only. Never traverse another mod's
                // delegate, interpolation, cache, sampler context or custom function.
                case DensityProgram s -> leaf = s.vanilla;
                case BinaryFunction.ConstAddSampler s -> { steps.add(new Step(Op.ADD, s.right(), 0)); leaf = s.left(); }
                case BinaryFunction.ConstMulSampler s -> { steps.add(new Step(Op.MUL, s.right(), 0)); leaf = s.left(); }
                case BinaryFunction.ConstSubSampler s -> { steps.add(new Step(Op.RSUB, s.left(), 0)); leaf = s.right(); }
                case BinaryFunction.ConstDivSampler s -> { steps.add(new Step(Op.RDIV, s.left(), 0)); leaf = s.right(); }
                case BinaryFunction.ConstMinSampler s -> { steps.add(new Step(Op.MIN, s.right(), 0)); leaf = s.left(); }
                case BinaryFunction.ConstMaxSampler s -> { steps.add(new Step(Op.MAX, s.right(), 0)); leaf = s.left(); }
                case UnaryFunction.ReciprocalSampler s -> { steps.add(new Step(Op.RDIV, 1, 0)); leaf = s.input(); }
                case UnaryFunction.SqrtSampler s -> { steps.add(new Step(Op.SQRT)); leaf = s.input(); }
                case UnaryFunction.SquareSampler s -> { steps.add(new Step(Op.SQUARE)); leaf = s.input(); }
                case UnaryFunction.CubeSampler s -> { steps.add(new Step(Op.CUBE)); leaf = s.input(); }
                case UnaryFunction.AbsSampler s -> { steps.add(new Step(Op.ABS)); leaf = s.input(); }
                case UnaryFunction.NegateSampler s -> { steps.add(new Step(Op.NEGATE)); leaf = s.input(); }
                case UnaryFunction.SqueezeSampler s -> { steps.add(new Step(Op.SQUEEZE)); leaf = s.input(); }
                case UnaryFunction.LeakyReLUSampler s -> { steps.add(new Step(Op.LEAKY, s.negativeFactor(), 0)); leaf = s.input(); }
                case ClampFunction.Sampler s -> { steps.add(new Step(Op.CLAMP, s.min(), s.max())); leaf = s.input(); }
                default -> { return leaf; }
            }
        }
        return leaf;
    }

    private static synchronized boolean available() {
        for (var ref=RETIRED.poll(); ref!=null; ref=RETIRED.poll()) {
            if (LIVE.remove(ref)) retired++;
        }
        saturated=LIVE.size()+reservations>=LIMIT;
        return !saturated;
    }

    private static synchronized boolean reserve() {
        if (!available() || FAILURES.sum()>=FAILURE_LIMIT) {
            refused++;
            return false;
        }
        reservations++;
        peak=Math.max(peak,LIVE.size()+reservations);
        saturated=LIVE.size()+reservations>=LIMIT;
        ATTEMPTS.incrementAndGet();
        return true;
    }

    private static synchronized void complete(Class<?> generated) {
        reservations--;
        if (generated!=null) LIVE.add(new WeakReference<>(generated,RETIRED));
        saturated=LIVE.size()+reservations>=LIMIT;
    }

    private static synchronized String lifetime() {
        available();
        return " liveKernels="+LIVE.size()+" reserved="+reservations+" peakKernels="+peak
            +" retiredKernels="+retired+" refusedKernels="+refused;
    }

    // Vanilla compiles bottom-up. Emit code on the first volume call so a fused parent never
    // pays for an otherwise unused child class. One sampler can be shared by multiple workers.
    private synchronized MethodHandle generate() {
        if (kernel != null || failed) return kernel;
        if (!reserve()) {
            pending = null;
            failed = true;
            return null;
        }
        Class<?> generated=null;
        long start = System.nanoTime();
        try {
            byte[] bytes = ClassFile.of().build(ClassDesc.of(DensityProgram.class.getPackageName() + ".Pointwise"),
                c -> c.withMethodBody("run", MethodTypeDesc.of(CD_void, BUFFER, BUFFER), ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, code -> {
                    var head = code.newLabel();
                    var end = code.newLabel();
                    code.iconst_0().istore(2).labelBinding(head)
                        .iload(2).aload(0).invokevirtual(BUFFER, "size", MethodTypeDesc.of(CD_int)).if_icmpge(end)
                        .aload(0).iload(2).aload(0).iload(2).invokevirtual(BUFFER, "get", MethodTypeDesc.of(CD_float, CD_int));
                    if (right != null) code.aload(1).iload(2).invokevirtual(BUFFER, "get", MethodTypeDesc.of(CD_float, CD_int));
                    for (Step step : pending) step.emit(code);
                    code.invokevirtual(BUFFER, "set", MethodTypeDesc.of(CD_void, CD_int, CD_float))
                        .iinc(2, 1).goto_(head).labelBinding(end).return_();
                }));
            var lookup = MethodHandles.lookup().defineHiddenClass(bytes, true);
            generated=lookup.lookupClass();
            var handle = lookup.findStatic(generated, "run",
                MethodType.methodType(void.class, DensityBuffer.class, DensityBuffer.class));
            BYTES.add(bytes.length);
            kernel = handle;
            return handle;
        } catch (ReflectiveOperationException | LinkageError | IllegalArgumentException unsupported) {
            FAILURES.increment();
            failed = true;
            return null;
        } finally {
            complete(generated);
            pending = null;
            COMPILE_NS.add(System.nanoTime() - start);
        }
    }

    @Override public float sampleValue(SamplerContext context, int x, int y, int z) {
        return vanilla.sampleValue(context, x, y, z);
    }

    @Override public void sampleVolume(SamplerContext ctx, DensityBuffer out, DensityVolume volume) {
        FillSample sample = THROUGHPUT && FillSample.CURRENT.isBound() ? FillSample.CURRENT.get() : null;
        if (sample != null) sample.wrappers++;
        if (!WorldgenOptimizations.isRuntimeEnabled() || out.size() != volume.size()
                || (out.getClass() != DensityBuffer.class && out.getClass() != ScopedDensityBuffer.class)) {
            vanilla.sampleVolume(ctx, out, volume);
            return;
        }
        MethodHandle run = kernel;
        if (run == null && (failed || (run = generate()) == null)) {
            FALLBACKS.increment();
            vanilla.sampleVolume(ctx, out, volume);
            return;
        }
        input.sampleVolume(ctx, out, volume);
        if (right == null) {
            execute(run, out, null, volume);
        } else {
            try (var scratch = ctx.acquireBuffer(volume)) {
                right.sampleVolume(ctx, scratch, volume);
                execute(run, out, scratch, volume);
            }
            MERGED.increment();
        }
        CALLS.increment();
        PASSES_SAVED.add(length - 1);
        VALUES.add(out.size());
        if (sample != null) {
            sample.calls++;
            sample.values += out.size();
            sample.passesAvoided += length - 1;
            if (right != null) sample.merged++;
        }
    }

    private void execute(MethodHandle run, DensityBuffer out, DensityBuffer scratch, DensityVolume volume) {
        DensityBuffer expected = AUDIT ? new Oracle(input, right, out, scratch).replay(vanilla, volume) : null;
        try {
            run.invokeExact(out, scratch);
        } catch (RuntimeException | Error failure) {
            throw failure;
        } catch (Throwable failure) {
            throw new IllegalStateException(failure);
        }
        if (AUDIT) {
            for (int i = 0; i < out.size(); i++) {
                int wanted = Float.floatToRawIntBits(expected.get(i));
                int actual = Float.floatToRawIntBits(out.get(i));
                if (wanted != actual) {
                    AUDIT_FAILURES.increment();
                    throw new AssertionError("Compiled volume mismatch " + vanilla.getClass().getName() + " "
                        + volume + " index=" + i + " expected=" + Integer.toHexString(wanted)
                        + " actual=" + Integer.toHexString(actual));
                }
            }
            AUDIT_CALLS.increment();
            AUDIT_VALUES.add(out.size());
        }
    }

    // Auditing is a correctness workload only. It never uses the generated instruction sequence as
    // its oracle. Replay Minecraft's actual volume methods, replacing each leaf with a read-only
    // view of the result already produced. No cache, generator, or custom sampler is called twice.
    private record Captured(DensityBuffer source) implements DensitySampler {
        @Override public void sampleVolume(SamplerContext context, DensityBuffer out, DensityVolume volume) {
            if (source == null || source == out || source.size() != out.size())
                throw new AssertionError("Invalid density audit buffers");
            out.copyFrom(source);
        }

        @Override public float sampleValue(SamplerContext context, int x, int y, int z) {
            throw new AssertionError("Scalar access in density volume audit");
        }
    }

    private record Oracle(DensitySampler left, DensitySampler right, DensityBuffer out, DensityBuffer scratch) {
        DensityBuffer replay(DensitySampler root, DensityVolume volume) {
            var expected = DensityBuffer.createUnpooled(volume.size());
            copy(root, false).sampleVolume(SamplerContext.EMPTY_UNCACHED, expected, volume);
            return expected;
        }

        private Captured first(boolean second, DensitySampler actual) {
            if (second || actual != left || right == null) throw new AssertionError("Unexpected density join");
            return new Captured(out);
        }

        private DensitySampler copy(DensitySampler node, boolean second) {
            // Both branches may use the same sampler object but yield distinct values. Bind by path.
            if (node == (second ? right : left)) return new Captured(second ? scratch : out);
            return switch (node) {
                case DensityProgram s -> copy(s.vanilla, second);
                case BinaryFunction.ConstAddSampler s -> new BinaryFunction.ConstAddSampler(copy(s.left(), second), s.right());
                case BinaryFunction.ConstMulSampler s -> new BinaryFunction.ConstMulSampler(copy(s.left(), second), s.right());
                case BinaryFunction.ConstSubSampler s -> new BinaryFunction.ConstSubSampler(s.left(), copy(s.right(), second));
                case BinaryFunction.ConstDivSampler s -> new BinaryFunction.ConstDivSampler(s.left(), copy(s.right(), second));
                case BinaryFunction.ConstMinSampler s -> new BinaryFunction.ConstMinSampler(copy(s.left(), second), s.right());
                case BinaryFunction.ConstMaxSampler s -> new BinaryFunction.ConstMaxSampler(copy(s.left(), second), s.right());
                case BinaryFunction.AddSampler s -> new BinaryFunction.AddSampler(first(second, s.left()), copy(s.right(), true));
                case BinaryFunction.MulSampler s -> new BinaryFunction.MulSampler(first(second, s.left()), copy(s.right(), true));
                case BinaryFunction.DivSampler s -> new BinaryFunction.DivSampler(first(second, s.left()), copy(s.right(), true));
                case BinaryFunction.MinSampler s -> new BinaryFunction.MinSampler(first(second, s.left()), copy(s.right(), true), s.rightMinValue());
                case BinaryFunction.MaxSampler s -> new BinaryFunction.MaxSampler(first(second, s.left()), copy(s.right(), true), s.rightMaxValue());
                case UnaryFunction.ReciprocalSampler s -> new UnaryFunction.ReciprocalSampler(copy(s.input(), second));
                case UnaryFunction.SqrtSampler s -> new UnaryFunction.SqrtSampler(copy(s.input(), second));
                case UnaryFunction.SquareSampler s -> new UnaryFunction.SquareSampler(copy(s.input(), second));
                case UnaryFunction.CubeSampler s -> new UnaryFunction.CubeSampler(copy(s.input(), second));
                case UnaryFunction.AbsSampler s -> new UnaryFunction.AbsSampler(copy(s.input(), second));
                case UnaryFunction.NegateSampler s -> new UnaryFunction.NegateSampler(copy(s.input(), second));
                case UnaryFunction.SqueezeSampler s -> new UnaryFunction.SqueezeSampler(copy(s.input(), second));
                case UnaryFunction.LeakyReLUSampler s -> new UnaryFunction.LeakyReLUSampler(copy(s.input(), second), s.negativeFactor());
                case ClampFunction.Sampler s -> new ClampFunction.Sampler(copy(s.input(), second), s.min(), s.max());
                default -> throw new AssertionError("Unbound density audit leaf " + node.getClass().getName());
            };
        }
    }

    /** CPU oracle includes signed zero, non-finite inputs, subnormals and odd-length tails. */
    static String differential() {
        float[] values = new float[4103];
        int[] bits = {0, 0x80000000, 1, 0x80000001, 0x7f800000, 0xff800000, 0x7fc00123};
        var random = new java.util.Random(20261213);
        for (int i = 0; i < values.length; i++) values[i] = Float.intBitsToFloat(i < bits.length ? bits[i] : random.nextInt());
        int[] calls = {0};
        DensitySampler fixture = new DensitySampler() {
            @Override public float sampleValue(SamplerContext ctx, int x, int y, int z) { return values[x]; }
            @Override public void sampleVolume(SamplerContext ctx, DensityBuffer out, DensityVolume volume) {
                calls[0]++;
                for (int i = 0; i < values.length; i++) out.set(i, values[i]);
            }
        };
        if (compile(fixture) != fixture) throw new AssertionError("Custom leaf must remain untouched");
        var volume = new DensityVolume(values.length, 1, 1, 0, 0, 0);
        var context = SamplerContext.EMPTY_UNCACHED;
        var ref = DensityBuffer.createUnpooled(values.length);
        var opt = DensityBuffer.createUnpooled(values.length);
        DensitySampler tail = new UnaryFunction.NegateSampler(fixture);
        DensitySampler[] cases = {
            new BinaryFunction.ConstAddSampler(new BinaryFunction.ConstMulSampler(fixture, -0.75f), -0.0f),
            new UnaryFunction.SquareSampler(new UnaryFunction.AbsSampler(tail)),
            new UnaryFunction.CubeSampler(new UnaryFunction.LeakyReLUSampler(tail, 0.125f)),
            new UnaryFunction.SqueezeSampler(new ClampFunction.Sampler(fixture, -2f, 2f))
        };
        for (var test : cases) {
            var compiled = compile(test);
            if (!(compiled instanceof DensityProgram program)) throw new AssertionError("No kernel " + summary());
            test.sampleVolume(context, ref, volume);
            compiled.sampleVolume(context, opt, volume);
            assertMatches(program, ref, opt);
        }
        if (calls[0] != cases.length * 2) throw new AssertionError("Duplicate or omitted leaf evaluation");
        int originalCalls = calls[0];
        int[] otherCalls = {0};
        DensitySampler other = new DensitySampler() {
            @Override public float sampleValue(SamplerContext ctx, int x, int y, int z) {
                return (x & 1) == 0 ? 0f : -0f;
            }
            @Override public void sampleVolume(SamplerContext ctx, DensityBuffer out, DensityVolume area) {
                if (calls[0] != originalCalls + ++otherCalls[0]) throw new AssertionError("Reordered or repeated leaf");
                for (int i = 0; i < out.size(); i++) out.set(i, i < 8 ? sampleValue(ctx, i, 0, 0) : (i % 7 - 3) * .5f);
            }
        };
        var product = new BinaryFunction.ConstMulSampler(other, -0.75f);
        DensitySampler[] joins = {
            new BinaryFunction.AddSampler(fixture, product),
            new BinaryFunction.MulSampler(fixture, product),
            new BinaryFunction.DivSampler(fixture, product),
            new BinaryFunction.MinSampler(fixture, product, -3f),
            new BinaryFunction.MaxSampler(fixture, product, 3f)
        };
        for (var join : joins) {
            // Exercise the real child-first planning order, without using the child as our oracle.
            var oracle = new BinaryFunction.ConstMaxSampler(new BinaryFunction.ConstMinSampler(join, 4f), -0f);
            var candidate = compile(new BinaryFunction.ConstMaxSampler(
                compile(new BinaryFunction.ConstMinSampler(compile(join), 4f)), -0f));
            if (!(candidate instanceof DensityProgram program) || program.length != 4 || program.right != other)
                throw new AssertionError("Join and three pointwise transforms did not fold into one pass");
            oracle.sampleVolume(context, ref, volume);
            candidate.sampleVolume(context, opt, volume);
            assertMatches(program, ref, opt);
            if (Float.floatToRawIntBits(oracle.sampleValue(context, 1, 0, 0))
                    != Float.floatToRawIntBits(candidate.sampleValue(context, 1, 0, 0)))
                throw new AssertionError("Scalar semantics changed");
        }
        if (otherCalls[0] != 2 * joins.length || calls[0] != originalCalls + 2 * joins.length)
            throw new AssertionError("Wrong binary evaluation count");
        DensitySampler chain = new UnaryFunction.SqrtSampler(new UnaryFunction.AbsSampler(
            new UnaryFunction.ReciprocalSampler(new BinaryFunction.ConstSubSampler(0.25f,
                new BinaryFunction.ConstDivSampler(1.75f, fixture)))));
        if (!(compile(chain) instanceof DensityProgram five) || five.length != 5)
            throw new AssertionError("Expected five passes to fuse");
        chain.sampleVolume(context, ref, volume);
        five.sampleVolume(context, opt, volume);
        assertMatches(five, ref, opt);
        if (calls[0] != originalCalls + 2 * joins.length + 2) throw new AssertionError("Wrong unary count");
        var unsupported = new BinaryFunction.ConstMulSampler(tail, Float.NaN);
        if (compile(unsupported) != unsupported) throw new AssertionError("Non-finite constant accepted");
        int[] failures = {0};
        DensitySampler throwsOnce = new DensitySampler() {
            @Override public float sampleValue(SamplerContext ctx, int x, int y, int z) { return 0; }
            @Override public void sampleVolume(SamplerContext ctx, DensityBuffer out, DensityVolume area) {
                failures[0]++;
                throw new IllegalStateException("leaf failed");
            }
        };
        try {
            compile(new UnaryFunction.AbsSampler(new BinaryFunction.AddSampler(fixture, throwsOnce)))
                .sampleVolume(context, opt, volume);
            throw new AssertionError("Missing leaf failure");
        } catch (IllegalStateException expected) {
            if (!"leaf failed".equals(expected.getMessage()) || failures[0] != 1 || calls[0] != originalCalls + 2 * joins.length + 3)
                throw new AssertionError("Repeated a failing evaluation", expected);
        }
        int[] sharedCalls = {0};
        if (AUDIT) {
            DensitySampler shared = new DensitySampler() {
                @Override public float sampleValue(SamplerContext ctx, int x, int y, int z) {
                    throw new AssertionError("Unexpected scalar access");
                }
                @Override public void sampleVolume(SamplerContext ctx, DensityBuffer out, DensityVolume area) {
                    out.fill(++sharedCalls[0] == 1 ? 2f : 5f);
                }
            };
            // Same object twice, distinct captured values. Suppressing or duplicating a call is wrong.
            var repeated = compile(new BinaryFunction.AddSampler(shared, new UnaryFunction.SquareSampler(shared)));
            if (!(repeated instanceof DensityProgram)) throw new AssertionError("Missing duplicate-leaf kernel");
            repeated.sampleVolume(context, opt, volume);
            if (sharedCalls[0] != 2 || opt.get(0) != 27f || opt.get(opt.size() - 1) != 27f)
                throw new AssertionError("Wrong density audit branch binding");
        }
        return "rawFloatMatches=" + values.length * (cases.length + joins.length + 1)
            + " leftLeafCalls=" + calls[0] + " rightLeafCalls=" + otherCalls[0] + " failingCalls=" + failures[0]
            + " sharedLeafCalls=" + sharedCalls[0];
    }

    private static void assertMatches(DensityProgram program, DensityBuffer a, DensityBuffer b) {
        if (program.kernel == null) throw new AssertionError("Fixture fell back " + summary());
        for (int i = 0; i < a.size(); i++) {
            int expected = Float.floatToRawIntBits(a.get(i)), actual = Float.floatToRawIntBits(b.get(i));
            if (expected != actual) throw new AssertionError("Raw density mismatch " + program.vanilla + " at " + i
                + " " + Integer.toHexString(expected) + " vs " + Integer.toHexString(actual));
        }
    }

    static String compilationSummary() {
        return "attempts=" + ATTEMPTS + " failures=" + FAILURES.sum() + " classBytes=" + BYTES.sum()
            + " codegenNs=" + COMPILE_NS.sum() + " plans=" + PLANS.sum() + " planNs=" + PLAN_NS.sum()
            + " fallbacks=" + FALLBACKS.sum() + lifetime();
    }

    static String summary() {
        return compilationSummary() + " calls=" + CALLS.sum() + " values=" + VALUES.sum() + " mergedCalls=" + MERGED.sum()
            + " passesAvoided=" + PASSES_SAVED.sum() + " audit=" + AUDIT + " auditCalls=" + AUDIT_CALLS.sum()
            + " auditValues=" + AUDIT_VALUES.sum() + " auditFailures=" + AUDIT_FAILURES.sum();
    }
}
