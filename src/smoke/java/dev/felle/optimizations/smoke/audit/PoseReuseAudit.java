package dev.felle.optimizations.smoke.audit;

import java.util.IdentityHashMap;

/** Counts reference-equal pose inputs in one preparation call. Identity is evidence of opportunity only. */
final class PoseReuseAudit {
    static final int ADJACENT = 1;
    static final int MODEL_LAST = 1 << 1;
    static final int PAIR_SEEN = 1 << 2;
    static final int CAPPED = 1 << 3;

    private static final class SeenModel {
        final IdentityHashMap<Object, Boolean> states = new IdentityHashMap<>();
        Object lastState;
    }

    private final int limit;
    private final IdentityHashMap<Object, SeenModel> models = new IdentityHashMap<>();
    private Object lastModel;
    private Object lastState;
    private int pairs;

    PoseReuseAudit(int limit) {
        if (limit < 1) throw new IllegalArgumentException("Expected a positive pair limit");
        this.limit = limit;
    }

    int observe(Object model, Object state) {
        int flags = model == lastModel && state == lastState ? ADJACENT : 0;
        lastModel = model;
        lastState = state;
        SeenModel seen = models.get(model);
        if (seen == null) {
            if (pairs >= limit) return flags | CAPPED;
            seen = new SeenModel();
            models.put(model, seen);
        } else if (seen.lastState == state) {
            flags |= MODEL_LAST;
        }
        seen.lastState = state;
        if (seen.states.containsKey(state)) return flags | PAIR_SEEN;
        if (pairs >= limit) return flags | CAPPED;
        seen.states.put(state, Boolean.TRUE);
        pairs++;
        return flags;
    }
}
