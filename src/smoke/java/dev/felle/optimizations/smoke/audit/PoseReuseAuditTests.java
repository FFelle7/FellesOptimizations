package dev.felle.optimizations.smoke.audit;

import java.util.ArrayList;
import java.util.List;

/** Run directly with javac/java. This fixture requires no Minecraft runtime. */
public final class PoseReuseAuditTests {
    public static void main(String[] args) {
        Object model = new Object();
        Object otherModel = new Object();
        Object state = new String("state");
        Object otherState = new String("state");
        PoseReuseAudit audit = new PoseReuseAudit(8);

        assertFlags(audit, model, state, 0);
        assertFlags(audit, model, state, PoseReuseAudit.ADJACENT | PoseReuseAudit.MODEL_LAST | PoseReuseAudit.PAIR_SEEN);
        assertFlags(audit, otherModel, state, 0);
        assertFlags(audit, model, state, PoseReuseAudit.MODEL_LAST | PoseReuseAudit.PAIR_SEEN);
        assertFlags(audit, model, otherState, 0);
        assertFlags(audit, model, state, PoseReuseAudit.PAIR_SEEN);

        assertFlags(new PoseReuseAudit(8), model, state, 0);

        PoseReuseAudit capped = new PoseReuseAudit(1);
        assertFlags(capped, model, state, 0);
        assertFlags(capped, model, otherState, PoseReuseAudit.CAPPED);
        assertFlags(capped, model, otherState, PoseReuseAudit.ADJACENT | PoseReuseAudit.MODEL_LAST | PoseReuseAudit.CAPPED);
        assertFlags(capped, otherModel, state, PoseReuseAudit.CAPPED);
        assertFlags(capped, model, state, PoseReuseAudit.PAIR_SEEN);
        System.out.println("Pose reuse audit identity, interleaving, scope reset and cap passed");
        testItemLists();
    }

    private static void testItemLists() {
        List<Integer> first = List.copyOf(new ArrayList<>(List.of(1, 2, 3)));
        List<Integer> equal = List.copyOf(new ArrayList<>(List.of(1, 2, 3)));
        var audit = new ItemListReuseAudit(2);
        assertItem(audit, first, -1, ItemListReuseAudit.Result.EXCLUDED);
        assertItem(audit, new ArrayList<>(first), 2, ItemListReuseAudit.Result.EXCLUDED);
        assertItem(audit, first, 2, ItemListReuseAudit.Result.FIRST_USE);
        assertItem(audit, equal, 2, ItemListReuseAudit.Result.FIRST_USE);
        assertItem(audit, first, 3, ItemListReuseAudit.Result.FIRST_USE);
        assertItem(audit, first, 2, ItemListReuseAudit.Result.REPEAT);
        assertItem(audit, List.of(9), 2, ItemListReuseAudit.Result.CAPPED);
        assertItem(new ItemListReuseAudit(2), first, 2, ItemListReuseAudit.Result.FIRST_USE);
        System.out.println("Item list audit identity, context/foil domain, mutable exclusion and cap passed");
    }

    private static void assertItem(ItemListReuseAudit audit, List<?> list, int domain, ItemListReuseAudit.Result expected) {
        var actual = audit.observe(list, domain);
        if (actual != expected) throw new AssertionError("Expected item result " + expected + ", got " + actual);
    }

    private static void assertFlags(PoseReuseAudit audit, Object model, Object state, int expected) {
        int actual = audit.observe(model, state);
        if (actual != expected) throw new AssertionError("Expected flags " + expected + ", got " + actual);
    }
}
