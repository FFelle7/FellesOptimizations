# Current private release · 13 December 2026

**0.1.0-beta.2 is qualified for private testing in clean, disposable dedicated-server profiles.** Use the universal JAR on either side. The supported performance target is the server. All four shortcuts require explicit opt-in. The same client profile passed safe restart, re-enable and removal. The settings file is independent of development and Beta 1. Beta 1 is preserved. Neither package replaces a full gameplay installation.

[Beta 2 private ZIP](private-beta/FellesOptimizations-0.1.0-beta.2-private.zip) · [Guide](private-beta/0.1.0-beta.2/README.md) · [Release evidence](private-beta/0.1.0-beta.2/evidence.json) · [Cycle 51+ results](implementation/cycle51/RESULTS.md) · [Ledger](COMPLETION_MATRIX.md)

The JAR is `bd7fca44018f8c0c6641ab0d832435c920017dbad5596b4f719df24b3fd5bd7b`. The distribution is `bf213d9545551ee0cfb68c856deb69cb87ad8dd00c6c5cc6e4bbc782e1206deb`. Three warmed allocation comparisons, four enchantment servers, eight clean server starts and six stock graphical sessions support this narrow decision. Read the nonempty-effect cost in the [equipment tests](implementation/cycle51/enchant/README.md). No performance guarantee for a complete server or renderer follows. Public release and a broadly configurable beta remain on hold.

The [live equipment result](implementation/cycle51/RESULTS.md#61--enchantment-context-allocation-in-active-combat) applies to the combined full-development flag. It gives no extra qualification to the private filter. The [S1 repair](implementation/cycle51/reentry.json) is also separate from private S1-Write. No private binary has changed.

## Historical decisions

# Release decision · 13 December 2026

**0.1.0-beta.1 is ready for private testing in a clean, dedicated test instance.** The default profile installs no optimization. Operators can enable one exact heap-buffer palette writer. Use the same universal JAR for either side. The entire development configuration, optional integrations, presets, assets and renderer changes are absent from this version. All existing full development builds and public distribution remain on hold.

[Private package](private-beta/FellesOptimizations-0.1.0-beta.1-private.zip) · [Guide](private-beta/0.1.0-beta.1/README.md) · [Checksums](private-beta/0.1.0-beta.1/SHA256SUMS) · [Campaign evidence](implementation/cycle43/RESULTS.md)

The distribution ZIP includes source, licenses, bug report, tested versions, instructions and machine-readable evidence. Its SHA-256 is `a876fe0c4a99bd95022f5f11daac8479be5043c614d864efd52b25d602ecf5e6`. The JAR SHA-256 is `7f7dfc65c90160e4562b1710587a1bb65c4c2af5925adffdc250c835bd93c584`. No public release or live gameplay replacement is authorized by this decision. The smaller build cannot preserve features of the full installed mods. No overall FPS, throughput or simulation benefit is claimed.

## Earlier assessment for full development builds

The following decision and instructions apply to the historical full builds only. Use the linked private guide for 0.1.0-beta.1.

# Beta readiness · 13 December 2026

**Private beta held. Public beta held. No release candidate or publication.** [Current blockers](RELEASE_BLOCKERS.md) · [Compatibility](COMPATIBILITY_MATRIX.md) · [SHA-256 inventory](CAMPAIGN_CHECKPOINT.md). The single local universal build is a test artifact. B8523AA6 reproduced byte for byte from a fresh source copy with the Gradle build cache disabled. C943266C corrects a diagnostic for vanilla section eligibility and the Sodium notice. Use [its separate verification record](implementation/cycle33/RESULTS.md#cycle-42--packaged-verification) for the newer binary. All 141 local cases passed for B8523AA6. See the [new trial record](implementation/cycle33/RESULTS.md). The existing installed JAR with the same version has different bytes. Do not mix their evidence.

[Seven real client launches](implementation/cycle33/parity-b852/clients.json), [four endpoint combinations](implementation/cycle33/parity-b852/joins.json), [removal and persistence checks](implementation/cycle33/parity-b852/vanilla-rollback-5f72396y.json) and [a source-only rebuild](implementation/cycle33/parity-b852/source-manifest.json) apply to the B8523AA6 file. The hidden graphical checks used development instrumentation. Three [graphics recovery sequences](implementation/cycle33/RESULTS.md#cycle-41--graphics-rollback-across-restarts) exercised 15 more launches. All 73 recorded fields matched after reopening. Missing Sodium and safe mode both preserved the first undo snapshot. [C943266C repeated the all-fields case](implementation/cycle33/parity-c943/contrast-rollback.json), including the missing-Sodium and safe-mode checks. A stock graphical client and actual installation recovery still need testing. C943266C has a [verified source rebuild](implementation/cycle33/parity-c943/archive-rebuild.txt). Experimental light tests hit two simulated tick timeouts. All three final suites passed under bounded wall clocks with explicit light values and byte parity checks.

## What is enabled

| Class | Current policy |
|---|---|
| Conservative infrastructure | Diagnostics, visibility service, particle settings, model context and the narrow locator integration. Fresh client startup reported five enabled, no failures. No additional optimization is certified lossless in this cycle. |
| Experimental lossless candidates | Culling, model and item shortcuts, packet reuse, generation, save smoothing, scheduling and GPU paths require individual evidence. Keep off. A tier label alone never qualifies one. |
| Changes to behavior or fidelity | Simulation governor, distance and animation budgets, particle filtering, locator limits and graphics presets require user selection. They can change what you see or simulate. |
| Unsupported | External owners or unsupported passes, unverified combinations and development overlays. Rejected methods stay out of promotion. See [ledger](COMPLETION_MATRIX.md). |

Existing flagged configurations can retain old opt-ins, including experimental values. For a conservative trial, start with a clean profile. Do not distribute test JSON or JVM arguments. Some research paths still share master switches. Separate controls and recovery tests are required before offering those paths individually.

## Installation and recovery for local testers

1. Use a disposable Minecraft 26.3 instance with Java 25, Fabric Loader 0.20.1 and Fabric API 0.165.0+26.3. The metadata allows a wider range. Only the tested combination has the evidence below. Start with a copy of the world and stop both processes before changing files.
2. Keep the prior JAR, world, settings and configuration backed up outside the mods directory. Place exactly one verified `FellesOptimizations-0.1.0.jar` under `mods` on the selected client, dedicated server or both. Exclude sources, test JARs, the local automation driver, sibling patches and duplicate versions. Sodium and FellesVisuals are optional.
3. Start normally. Compare the startup `Runtime provenance` line and SHA with the intended file. Check `/fellesopt stats` on the client and the administrator commands `/fellesoptserver status`, `/fellesoptserver stats` and `/fellesoptserver trace` on the server. An early mixin count does not establish work. Record feature decisions, fallbacks and relevant nonzero activity counters.
4. Client settings live in `config/fellesoptimizations.json`. Dedicated settings use `config/fellesoptimizations-server.json`. Edit with the game closed, then restart. The `features` map contains booleans. `settings` controls numbers, `effects` and `disabled_particles` filter visuals. Keep `experimental` empty and remove any matching JVM overrides. To reverse a trial, restore the original files and remove overrides while stopped.
5. The first legacy client migration saves `config/fellesoptimizations-before-lossless.json`, marks `lossless_config_v1`, clears particle exclusions and resets optional features. A differing old snapshot now stops automatic migration and preserves both files. New migrations associate their own backup by SHA-256. Pre-existing v1 profiles without a backup digest require inspection and an explicit `/fellesopt preset undo-migration confirm-legacy`. That command restores only FO settings for unbound v1 profiles. It cannot attach an old graphics backup. Manual configuration changes since startup block writes until restart. A failed preset restoration retains the snapshot. Restart after migration undo and check all affected settings. Preserve your own backup when reusing an existing profile. `/fellesopt preset undo-migration` restores the saved selection for restart. `/fellesopt preset undo` reverses a graphics preset separately. For exact rollback, restore your own byte copies with the process stopped, including the previous JAR and any changed options.
6. If startup fails, the next guarded launch suppresses optional hooks. Force this with `-Dfellesoptimizations.safe=true` for one run. A malformed file stays available for inspection. If the problem persists, remove the JAR while stopped, restore a known-good copy and retry the smallest supported setup. If world data looks wrong, stop immediately, preserve evidence and work from a separate verified backup. Removing code cannot reverse saved mutations.

## Local build and checks

Use the repository Gradle wrapper on JDK 25. The development build expects the matching Sodium compile dependency in `libs`. Players need no development tools. See [test commands and scopes](BENCHMARKS.md). Run `python tools/check-completion-evidence.py` for the stored test record. Run `python tools/check-artifact.py` on the built JAR and compare its SHA against the tested runtime. The archive scan checks duplicate entries, metadata, advertised classes, asset allowlist, private strings and exclusion of fixtures. FO declares LGPL-3.0-only and includes LICENSE, COPYING and [third-party notices](THIRD_PARTY.md). Fabric API and Loader remain external. No new upstream code ports. A file allowlist cannot establish ownership of an icon or shader. Verify source distribution and asset provenance before redistribution. No sibling distribution is authorized here.

## Changes and reporting

Cycle 32 narrows startup defaults, moves automation outside the universal JAR, fixes server ownership and fallback issues, separates trace from scheduling, and strengthens packaging and parity checks. No FPS or throughput guarantee. [Progress](PROGRESS.md) tracks the experiments.

Report the expected and actual behavior, minimal reproduction, affected side and dimension, exact SHA and code source, Minecraft, Java, Loader, API, optional mods, resource and shader packs, OS, GPU and driver, relevant settings and safe-mode outcome. Include sanitized logs, crash report, counters and the first bad build if known. Remove account data, tokens, private addresses and personal paths. Keep world data private.
