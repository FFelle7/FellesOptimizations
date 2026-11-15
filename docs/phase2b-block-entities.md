# Phase 2b: block-entity culling

Original implementation; no Sodium or Entity Culling code was copied. SAFE, runtime switchable, and disabled
when `entityculling` is present. Requires the existing visibility worker. The remaining Phase 2b features
(particles, leaves and item frames) are still pending.

## Verified 26.3 hooks

Checked the local Minecraft 26.3 sources and `libs/sodium-fabric-0.9.2+mc26.3.jar` with `javap -c -p`.

- `LevelExtractor.extract(DeltaTracker, Camera, float)` calls
  `extractVisibleBlockEntities(Camera, float, LevelRenderState)`. A MixinExtras operation wrapper around that call
  establishes the camera and publishes results, including when Sodium replaces the callee using cancellation.
- `BlockEntityRenderDispatcher.tryExtractRenderState(BlockEntity, float, ModelFeatureRenderer.CrumblingOverlay,
  boolean)` returns a nullable `BlockEntityRenderState`. A HEAD injection returns null for hidden objects before
  allocation or extraction. This is called by **both vanilla and SodiumWorldRenderer** each frame.
- `BlockEntityRenderer.shouldRenderOffScreen()` has **no block-entity argument** in 26.3. There is no render-bounds
  method on that interface. Global renderers, including beacons, always pass through.
- `ClientLevel.destructionProgress()` maps full packed block positions to sorted breaking-progress sets.
  Both a supplied crumbling overlay and a nonempty progress set inhibit culling.

### Why the Sodium predicate is not used

`BlockEntityRenderHandler.instance().addRenderPredicate(BlockEntityType<T>, BlockEntityRenderPredicate<T>)`
exists, and its predicate receives `(BlockGetter, BlockPos, T)`. In 0.9.2, the predicate is evaluated during chunk
meshing through `ExtendedBlockEntityType.shouldRender`. It is **not** reevaluated during per-frame block-entity
extraction. A camera-dependent predicate could leave an object absent until the next rebuild, and would access
render-thread state from a meshing worker. No predicate is registered and no Sodium classes are mixed into.
The static-geometry phase must account for this limitation too.

## Conservative bounds and identity

The supported vanilla renderers are Chest, StandingSign, HangingSign, ShulkerBox, Bell, Banner, DecoratedPot and
EnchantTable. Each uses the block cube expanded by one full block on every side to include animation, double-chest
neighbours and sign text. Objects within 2.5 blocks of that expanded box pass through. Unknown or replaced renderer
classes, spawners and other renderers with arbitrary contents stay visible. Beds/skulls and further renderer types
can be added after checking their bounds. A camera inside a full opaque block disables the feature for that frame.

Visibility consumer maps retain separate 64-bit identities for entities, block entities and future particle
sections. A block position is never truncated or combined with high namespace bits, preventing aliases at negative
and distant coordinates. Missing, stale or displaced-camera results retain the visibility service's visible fallback.
The shared worker now enforces a 50 ms interval. Previously, `endFrame()` unparked it every rendered frame, so
high FPS bypassed the intended limit and multiplied ray-casting work. A regression test repeatedly publishes fast
frames and asserts that worker passes stay bounded independently of the publication rate.

Both entity and block-entity culling stand down while FakeHax Xray is active. The compat helper reflects only on
`fakehax.systems.modules.Modules.get()` and `isActive(Class)` with the Xray class, once per consumer per frame.
Those public signatures were verified in the read-only sibling source. A reflection failure disables the caller's
feature through its existing fail-visible handler. No FakeHax event or rendering method is modified.

## Validation

The smoke scene includes 256 workload chests plus explicit hidden/visible chest and sign pairs, a nearby chest,
and a global beacon with a base. It tests off/on switching, block culling with entity culling disabled, breaking
progress and recovery, wall removal/restoration, then runs the real per-feature benchmark. The full-stack scenario
also activates and deactivates FakeHax Xray, checks both cullers stand down, and restores the original module state.
Saved on/off screenshots must be inspected. Smoke runs disable VSync and the 120 fps cap for meaningful timings.
Unit tests cover cross-consumer independence, all identity bits, eviction and world reset.
There are 47 checks in total. `-PsmokeProfile` on either smoke task enables the installed JDK's JFR profiler and
saves the recording under the run directory's `fellesoptimizations/` folder. Benchmark reports now retain per-round
duration, largest frame and slow-frame totals alongside the unfiltered aggregate results.

Lunar validation remains a user gate; do not copy the built jar into Lunar without permission.

Measurements on 2026-11-15, OpenGL on this machine, fixed camera, VSync off and framerate limit set to unlimited:

| Scene | Mean FPS off → on | 1% low FPS off → on | Report |
| --- | --- | --- | --- |
| Sodium dev client, 256-chest scene | 711.5 → 934.2 (+31.3%) | 194.6 → 249.7 | `run-smoke/fellesoptimizations/bench-20261115-132525.txt` |
| Sodium dev client, repeat on final code | 692.1 → 899.7 (+30.0%) | 168.7 → 204.7 | `run-smoke/fellesoptimizations/bench-20261115-133131.txt` |
| FellesVisuals + FakeHax full stack, same scene | 242.6 → 261.8 (+7.9%) | 80.5 → 90.8 | `run/fellesoptimizations/bench-20261115-132845.txt` |
| Full stack, anomalous repeat before worker fix | 257.3 → 179.7 (-30.2%) | 95.0 → 4.9 | `run/fellesoptimizations/bench-20261115-133352.txt` |
| Full stack, profiled repeat before worker fix | 276.3 → 287.2 (+3.9%) | 100.0 → 107.7 | `run/fellesoptimizations/bench-20261115-133757.txt` |

These are three alternating four-second rounds per state in a synthetic scene, not a prediction for server FPS.
The earlier capped run is excluded from performance evidence. Both scenarios passed, including the full-stack
Xray activation/recovery check, and their on/off/wall-open screenshots were visually inspected. Vulkan, Iris and
a client without Sodium have not been run for this sub-feature; the shared vanilla call path was source-verified.
Sodium Extra is not in the dev `run/mods` stack; the Lunar gate covers the user's complete installed stack.

The anomalous repeat is retained above: its aggregate was dominated by a long stall despite the enabled p99
being lower (8.57 ms versus 9.82 ms). The old report lacks individual frame timestamps, so its cause is unknown.
The subsequent JFR run did not reproduce it: every measured benchmark frame was under 50 ms, and block-entity
culling improved all three rounds. That recording identified the excessive worker pass rate fixed above; it does
not establish the cause of the earlier stall. The rows above precede that worker scheduling fix.

Final bounded-worker measurements:

| Scene | Mean FPS off → on | 1% low FPS off → on | Report |
| --- | --- | --- | --- |
| Full stack, JFR enabled | 260.9 → 278.4 (+6.7%) | 94.2 → 107.0 (+13.7%) | `run/fellesoptimizations/bench-20261115-134204.txt` |
| Sodium dev client | 764.6 → 1044.7 (+36.6%) | 209.1 → 277.2 (+32.6%) | `run-smoke/fellesoptimizations/bench-20261115-134440.txt` |

All six block-entity benchmark segments completed without a frame over 50 ms, and every enabled round was faster.
The visibility pass count at smoke completion fell from 42,824 to 1,792 across the two comparable profiled runs.
Recordings: `run/fellesoptimizations/smoke-mwhtj4jd.jfr` (before) and `smoke-mwhtocn4.jfr` (after, same directory).
The final build and all 47 checks passed. Both final smoke runs passed with zero disabled-by-failure features;
their six on/off/wall-open screenshots were inspected after the clients exited. Lunar validation is still pending.
