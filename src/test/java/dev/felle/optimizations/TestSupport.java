package dev.felle.optimizations;

import java.util.ArrayList;
import java.util.List;

/** Minimal dependency-free test harness: named cases, a pass/fail summary, non-zero exit on failure. */
public final class TestSupport {
    /** Whether these tests run against FClient, whose build changes some defaults, or against this project alone. */
    public static final boolean FCLIENT = TestSupport.class.getResource("/dev/felle/visuals/ui/FClient.class") != null;

    private final String suite;
    private final List<String> failures = new ArrayList<>();
    private int passed;

    public TestSupport(String suite) { this.suite = suite; }

    public interface Case { void run() throws Exception; }

    public void test(String name, Case body) {
        try {
            body.run();
            passed++;
        } catch (Throwable t) {
            failures.add(name + ": " + t);
            System.err.println("FAIL " + suite + " / " + name);
            t.printStackTrace();
        }
    }

    public static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    public static void near(double actual, double expected, double tolerance, String message) {
        if (Math.abs(actual - expected) > tolerance) throw new AssertionError(message + ": expected " + expected + " got " + actual);
    }

    public void finish() {
        System.out.println(suite + ": " + passed + " passed, " + failures.size() + " failed");
        if (!failures.isEmpty()) {
            for (String f : failures) System.err.println("  " + f);
            System.exit(1);
        }
    }
}
