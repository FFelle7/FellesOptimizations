package dev.felle.optimizations.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * One isolated optimization: its own mixin package, its own toggle, and its own failure state.
 *
 * <p>This class must never reference Minecraft classes: the mixin gate loads it before any game class exists.
 *
 * <p>A feature's logic runs only when {@link #active()} is true, which needs every mixin the gate let through to
 * have been applied, no runtime failure, no conflicting mod, and every required feature active as well.
 */
public final class Feature {
    private static final Logger LOG = LoggerFactory.getLogger("FellesOptimizations");

    public final String id;
    public final Tier tier;
    public final String description;
    /** Mod ids that make this feature stand down when installed. */
    public final List<String> conflicts;
    /** Sub-package under {@code dev.felle.optimizations.mixin} that holds this feature's mixins, or null for none. */
    public final String mixinPackage;
    /** True when the feature can be switched at runtime (otherwise a change needs a restart). */
    public final boolean runtimeSwitchable;
    /** Features that must be active for this one to work. */
    public final List<Feature> requires;
    /** True for internal services that the user does not toggle directly (still shown in stats). */
    public final boolean internal;

    // Decided once at boot by the mixin gate.
    private volatile boolean configEnabled;
    private volatile String conflictMod;
    private volatile boolean safeModeBlocked;
    private volatile boolean booted;

    // Mixin bookkeeping: "target|mixin" pairs the gate let through, and those Mixin reported as applied.
    private final Set<String> expected = Collections.synchronizedSet(new LinkedHashSet<>());
    private final Set<String> applied = Collections.synchronizedSet(new LinkedHashSet<>());

    // Runtime state.
    private volatile boolean runtimeEnabled = true;
    private volatile String failure;
    private volatile boolean active;
    private final List<Runnable> listeners = new ArrayList<>();
    private BooleanSupplier extraCondition = () -> true;

    private Feature(Builder b) {
        this.id = b.id;
        this.tier = b.tier;
        this.description = b.description;
        this.conflicts = List.copyOf(b.conflicts);
        this.mixinPackage = b.mixinPackage;
        this.runtimeSwitchable = b.runtimeSwitchable;
        this.requires = List.copyOf(b.requires);
        this.internal = b.internal;
    }

    public static Builder builder(String id, Tier tier) { return new Builder(id, tier); }

    // ---- boot (mixin gate) -------------------------------------------------------------------------------

    /** Called once by {@link Boot} with the decisions taken before any mixin is selected. */
    void boot(boolean configEnabled, String conflictMod, boolean safeModeBlocked) {
        this.configEnabled = configEnabled;
        this.conflictMod = conflictMod;
        this.safeModeBlocked = safeModeBlocked;
        this.runtimeEnabled = configEnabled;
        this.booted = true;
        refresh();
    }

    /** True when this feature's mixins may be applied at all. */
    public boolean gateOpen() {
        if (!booted || conflictMod != null || safeModeBlocked) return false;
        // A feature that can be switched at runtime keeps its mixins even when off, so it can be turned on later.
        if (!configEnabled && !runtimeSwitchable) return false;
        for (Feature r : requires) if (!r.gateOpen()) return false;
        return true;
    }

    /** Called by the gate when it lets a mixin through for {@code target}. */
    void expect(String target, String mixin) {
        if (expected.add(target + "|" + mixin)) refresh();
    }

    /** Called by the gate from {@code postApply}. */
    void markApplied(String target, String mixin) {
        applied.add(target + "|" + mixin);
        refresh();
    }

    /** Target classes whose mixins have not been applied yet (classes not loaded yet, or failed). */
    public List<String> pendingTargets() {
        List<String> out = new ArrayList<>();
        synchronized (expected) {
            for (String pair : expected) {
                if (!applied.contains(pair)) {
                    String target = pair.substring(0, pair.indexOf('|'));
                    if (!out.contains(target)) out.add(target);
                }
            }
        }
        return out;
    }

    public List<String> pendingMixins() {
        List<String> out = new ArrayList<>();
        synchronized (expected) {
            for (String pair : expected) if (!applied.contains(pair)) out.add(pair.substring(pair.indexOf('|') + 1));
        }
        return out;
    }

    public boolean allMixinsApplied() {
        synchronized (expected) {
            return applied.containsAll(expected);
        }
    }

    public int expectedMixinCount() { return expected.size(); }

    public int appliedMixinCount() { return applied.size(); }

    // ---- runtime -----------------------------------------------------------------------------------------

    /** Hot-path check: true when this feature's logic may run this frame. */
    public boolean active() { return active; }

    /** Extra condition (for example "Sodium is loaded") folded into {@link #active()}. */
    public Feature withCondition(BooleanSupplier condition) {
        this.extraCondition = condition;
        refresh();
        return this;
    }

    public boolean runtimeEnabled() { return runtimeEnabled; }

    /** Check whether a saved opt-in can work here, even when the runtime switch itself is off. */
    public boolean canEnable() {
        if (!booted || safeModeBlocked || conflictMod != null || failure != null) return false;
        for (Feature r : requires) if (!r.active()) return false;
        return allMixinsApplied() && extraCondition.getAsBoolean();
    }

    /** Switches the feature on or off now. Returns false when it cannot be switched (conflict, failure, restart needed). */
    public boolean setRuntimeEnabled(boolean on) {
        if (on && !gateOpen()) return false;
        if (!runtimeSwitchable && on != configEnabled) return false;
        runtimeEnabled = on;
        refresh();
        return true;
    }

    /** Disables this feature for the rest of the session after an unexpected error in its own code. */
    public void fail(String where, Throwable error) {
        if (failure != null) return;
        failure = where + ": " + error;
        LOG.error("FellesOptimizations feature '{}' failed in {} and is now off for this session", id, where, error);
        refresh();
    }

    public String failure() { return failure; }

    public String conflictMod() { return conflictMod; }

    public boolean configEnabled() { return configEnabled; }

    public boolean safeModeBlocked() { return safeModeBlocked; }

    /** Runs {@code listener} whenever {@link #active()} may have changed. */
    public synchronized void onChange(Runnable listener) { listeners.add(listener); }

    void refresh() {
        boolean now = booted && gateOpen() && runtimeEnabled && failure == null && allMixinsApplied() && extraCondition.getAsBoolean();
        if (now) for (Feature r : requires) if (!r.active()) { now = false; break; }
        boolean changed = now != active;
        active = now;
        if (changed) {
            // The dependency graph is acyclic. Propagate pending targets as well as toggles and failures.
            for (Feature dependent : Features.ALL) if (dependent.requires.contains(this)) dependent.refresh();
            List<Runnable> copy;
            synchronized (this) { copy = new ArrayList<>(listeners); }
            for (Runnable r : copy) {
                try { r.run(); } catch (Throwable t) { LOG.warn("Listener for feature {} failed", id, t); }
            }
        }
    }

    /** Short status for logs, commands and the options page. */
    public String status() {
        if (conflictMod != null) return "off: stands down for " + conflictMod;
        if (safeModeBlocked) return "off: safe mode";
        if (failure != null) return "off: failed (" + failure + ")";
        if (!gateOpen()) {
            for (Feature r : requires) if (!r.gateOpen()) return "off: needs " + r.id;
            return configEnabled ? "off" : "off (restart to enable)";
        }
        if (!allMixinsApplied()) {
            List<String> pending = pendingMixins();
            return "inert: waiting for " + pending.size() + " mixin(s) " + pending;
        }
        if (!runtimeEnabled) return "off";
        for (Feature r : requires) if (!r.active()) return "off: needs " + r.id;
        if (!extraCondition.getAsBoolean()) return "off: not available here";
        return "on";
    }

    @Override public String toString() { return id; }

    public static final class Builder {
        private final String id;
        private final Tier tier;
        private String description = "";
        private final List<String> conflicts = new ArrayList<>();
        private String mixinPackage;
        private boolean runtimeSwitchable;
        private final List<Feature> requires = new ArrayList<>();
        private boolean internal;

        private Builder(String id, Tier tier) { this.id = id; this.tier = tier; }

        public Builder description(String d) { this.description = d; return this; }
        public Builder conflicts(String... modIds) { conflicts.addAll(List.of(modIds)); return this; }
        public Builder mixins(String pkg) { this.mixinPackage = pkg; return this; }
        public Builder runtimeSwitchable() { this.runtimeSwitchable = true; return this; }
        public Builder requires(Feature... features) { requires.addAll(List.of(features)); return this; }
        public Builder internal() { this.internal = true; return this; }
        public Feature build() { return new Feature(this); }
    }
}
