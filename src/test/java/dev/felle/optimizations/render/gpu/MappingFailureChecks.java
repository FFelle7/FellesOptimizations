package dev.felle.optimizations.render.gpu;

import static dev.felle.optimizations.TestSupport.check;

import dev.felle.optimizations.TestSupport;
import java.util.ArrayList;
import java.util.List;

/** Simulated GL calls only. No driver state, context or startup override required. */
public final class MappingFailureChecks {
    public static void register(TestSupport tests) {
        tests.test("reject only the captured buffer, once and after unbinding", () -> {
            for (int name : new int[]{42, Integer.MIN_VALUE, -1, 0}) {
                var operations = new ArrayList<Integer>();
                var cause = new IllegalStateException("map");
                var result = DeviceStorage.releaseUnowned(cause, name,
                        () -> operations.add(0), operations::add);
                check(cause == result && cause.getSuppressed().length == 0, "primary fault");
                check(operations.equals(name == 0 ? List.of(0) : List.of(0, name)), "cleanup order");
            }
        });
        tests.test("cleanup faults retain the map failure and attempt deletion once", () -> {
            var cause = new IllegalStateException("map");
            var unbind = new IllegalStateException("unbind");
            var deletion = new UnsatisfiedLinkError("delete");
            var result = DeviceStorage.releaseUnowned(cause, 17,
                    () -> { throw unbind; }, id -> { check(id == 17, "wrong target"); throw deletion; });
            check(result == cause && List.of(result.getSuppressed()).equals(List.of(unbind, deletion)),
                    "suppressed diagnostics");
        });
        tests.test("unselected storage cannot free an engine buffer", () -> {
            check(Boolean.FALSE.equals(DeviceStorage.health().get("selected")), "unexpected device");
            check(Boolean.FALSE.equals(DeviceStorage.health().get("rendererLive")), "unexpected renderer permit");
            DeviceStorage.nullMapping(17);
            check(Integer.valueOf(0).equals(DeviceStorage.health().get("failures")), "unexpected failure");
        });
    }
}
