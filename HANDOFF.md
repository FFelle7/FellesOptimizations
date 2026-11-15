# FellesOptimizations — full plan and hand-over for the next agent

Read this whole file before writing code. `PLAN.md` is the original approved plan; this file supersedes it where they
differ, and adds everything learned while building Phases 0–2 (entities).

---

## 1. Goal and hard constraints

FellesOptimizations is **one Fabric client mod for Minecraft 26.3** that replaces every other optimization mod. The user
runs exactly five mods in **Lunar Client 26.3**:

1. Sodium (Lunar supplies its own build, 0.9.2+mc26.3)
2. Sodium Extra
3. FakeHax (`E:\Minecraft-Mods-Plugins\Fakehax26-3`, mod id `fakehax`, trimmed Meteor fork, GPL-3.0)
4. FellesVisuals (`E:\Minecraft-Mods-Plugins\Felles-Visuals`, mod id `fellesvisuals`, package `dev.felle.visuals`)
5. FellesOptimizations (this repo, `E:\FellesOptimizations`)

The sibling mod folders under `E:\Minecraft-Mods-Plugins` are **read-only reference**. Never edit them.

User decisions (do not re-ask):
- Plays servers and singleplayer equally.
- Code may be ported from open-source mods where the licence allows → this mod is **LGPL-3.0**, credits in `THIRD_PARTY.md`.
- **Never copy** Sodium (Polyform Shield) or Entity Culling (restrictive licence). Original implementations only.
- **C2ME is excluded** (does not work in Lunar). ScalableLux/Starlight excluded too.
- Commits: local only, one per phase (or per sub-feature). **No remote, no push.**

### Ground rules for all code
1. **Backend-neutral.** 26.3 ships OpenGL *and* Vulkan backends (`com.mojang.renderpearl`). Hook the *extract* and
   *submit* stages only. Never call GL or Vulkan.
2. **Hands-off zones** (owned by FellesVisuals / FakeHax / Lunar): no mixins into sky, fog, clouds, weather, lightmap
   contents, camera, HUD, GUI, fonts, player layers/capes, title screen. No mixins into Sodium's `RenderSectionManager`,
   `ChunkBuilderMeshingTask`, `ChunkMeshBufferBuilder`.
3. **Tiers.** SAFE = identical to vanilla, on by default. VISUAL = slight look change, off by default. AGGRESSIVE =
   behaviour change, off by default.
4. **Every feature isolated:** own mixin package, own toggle, stands down if the original mod is installed, can never
   crash the game (catch `Throwable` in hooks → `feature.fail(...)`).
5. **`@Inject` and MixinExtras wrappers only.** No `@Overwrite`, no `@Redirect`. `@Invoker`/`@Accessor` are fine.
6. **Measure or drop.** A feature ships only if `/fellesopt bench` (or a heap/tick measurement) shows a gain. Anything
   vanilla 26.3 already does is dropped.
7. **Real camera position.** All visibility tests use `Camera.position()`, never the player position (FellesVisuals'
   AFK/cinema cameras and FakeHax's FreeLook detach the camera).
8. **Confirm every hook against the 26.3 sources before writing the mixin** (see §4). Names in this file marked
   *(verify)* have NOT been checked.

---

## 2. Toolchain and environment

- Loom `net.fabricmc.fabric-loom` 1.19.3, Gradle 9.8.2 (wrapper in repo), Java 25 (Temurin 25.0.5 installed).
- `com.mojang:minecraft:26.3` with **Mojang names** (no mappings line), `net.fabricmc:fabric-loader:0.20.1`,
  `net.fabricmc.fabric-api:fabric-api:0.165.0+26.3`.
- Sodium: `libs/sodium-fabric-0.9.2+mc26.3.jar` as `compileOnly` + `localRuntime`. **Never bundle it.**
- MixinExtras 0.5.x is provided by Fabric Loader.
- Git: `C:\Program Files\Git\cmd\git.exe` (may need `$env:Path = "C:\Program Files\Git\cmd;$env:Path"` in PowerShell).
  Repo-local identity user.name `Felle`.
- Shell is Windows PowerShell 5.1 (no `&&`; use `;`).
- **Decompiled 26.3 sources:**
  `E:\Minecraft-Mods-Plugins\Felles-Visuals\.gradle\loom-cache\minecraftMaven\net\minecraft\minecraft-merged-1b0498e74c\26.3\minecraft-merged-1b0498e74c-26.3-sources.jar`
  Extract to a scratch folder with `jar xf <jar>` and grep. Sodium classes: `jar xf libs/sodium-*.jar`, read with `javap -c -p`.
- **Lunar mods folder:** `C:\Users\felix\.lunarclient\profiles\26\mods\fabric-26.3` (already contains our jar,
  FellesVisuals, FakeHax, fabric-api, cloth-config, YACL, modmenu, and a `.disabled` Sodium because Lunar brings its own).
- Lunar's game directory is `C:\Users\felix\AppData\Roaming\.minecraft` (bench reports land in `fellesoptimizations\` there).

### Commands
| Command | What it does |
|---|---|
| `.\gradlew.bat build` | Builds `build/libs/FellesOptimizations-<version>.jar` |
| `.\gradlew.bat check` | Runs all dependency-free test classes (JavaExec tasks) |
| `.\gradlew.bat runSmokeClient` | Dev client in `run-smoke/`: creates a world, checks culling end to end, runs `/fellesopt stats/jvm/bench`, exits 0 on PASS, 1 on FAIL. Report: `run-smoke/fellesoptimizations-smoke.txt` |
| `.\gradlew.bat runFullStackSmokeClient` | Same scenario in `run/` with the jars in `run/mods` (FellesVisuals 0.10.0, FakeHax 5.13.0, cloth-config, YACL, modmenu — FakeHax hard-depends on cloth-config and YACL) |
| `.\gradlew.bat runClient` | Plain dev client in `run/` |

Run smoke tasks in the background; they take 2–4 minutes. Always check the screenshots they save; once a "PASS" hid a
camera that had drifted out of position (the smoke test now waits until the player is exactly in place).

---

## 3. Current state (end of first build session, 2026-11-15)

Commits: `4916127` Phase 0, `d6304fe` Phase 1, `ddef960` Phase 2 entities, plus this hand-over.
(`d6304fe` alone does not compile; it references Phase 2 classes. HEAD builds.)

Verified:
- `gradlew clean build check`: 43 tests pass.
- Both smoke runs PASS, no mixin errors with FellesVisuals + FakeHax loaded.
- **User ran it in Lunar 26.3**: loads, all features on, `/fellesopt stats` and `/fellesopt bench` work.
  Bench in a light scene: +15% mean fps, 1% low 53.6 → 106.1 (noisy: only 2 of 10 entities hidden at ~1400 fps).

Known limitations:
- On Lunar, GC pause times read as 0 ms (sub-millisecond pauses, `GcInfo` has ms resolution), so stutter attribution
  cannot tag GC there. Possible improvement: use `GcInfo.getDuration()` together with notification timing, or tag
  "chunk work" via Sodium/vanilla section-rebuild counts (the plan also wants "autosave" tagging; not done).
- Iris/shaders: not supported or tested. Hidden entities' shadows in shader packs may vanish (see Phase 8 compat item).

### Phase 2b block-entity addition (2026-11-15; Lunar gate pending)
- Block-entity culling is implemented, isolated and runtime switchable. Unknown/unbounded renderer classes stay visible.
- Both cullers stand down during FakeHax Xray, with activation/recovery checked in the full-stack smoke.
- The shared visibility worker now enforces its intended 50 ms interval, independent of rendered FPS.
- Offline `build check` passed: **47 checks**. Both final smoke tasks passed with **0 disabled by failure**;
  the on/off/wall-open screenshots were inspected after exit.
- Final synthetic 256-chest benchmark: **+36.6%** mean FPS in the Sodium dev client, **+6.7%** in the profiled full stack;
  full-stack 1% low **94.2 → 107.0**. One earlier anomalous repeat had a long stall of unknown cause; it is retained
  in `docs/phase2b-block-entities.md` alongside the positive repeats and final measurements.
- Benchmark reports now include per-round maxima and slow-frame totals. Add `-PsmokeProfile` to a smoke task for JFR.
- Nothing was copied into Lunar. **Next: user Lunar test, then the remaining Phase 2b particles and leaves/item frames.**

### Code map (`src/main/java/dev/felle/optimizations/`)
| Path | Role |
|---|---|
| `FellesOptimizationsClient` | Entrypoint: events, commands, force-loads pending mixin targets at `CLIENT_STARTED`, logs the summary line, clears crash marker |
| `core/Tier`, `Feature`, `Features` | Registry. `Feature` holds tier, conflicts, mixin package, runtime switch, failure, applied-mixin bookkeeping; `active()` is the hot-path check |
| `core/MixinGate` | `IMixinConfigPlugin` for **every** config. Skips mixins of off/conflicted/safe-mode-blocked features; records `postApply` so half-applied features stay inert |
| `core/Boot` | Reads `config/fellesoptimizations.json`, crash guard, conflict detection, `persist()` for toggles |
| `core/FeatureConfig`, `CrashGuard`, `LunarEnv` | Config file (Gson), boot marker `config/fellesoptimizations.boot`, Lunar detection |
| `api/FellesOptApi` | `exemptFromCulling(Predicate/EntityType)`, `inhibitThrottle(BooleanSupplier)` (inhibitors not consumed yet → Phase 3) |
| `compat/SodiumOptionsPage` | Sodium `ConfigEntryPoint`, registered under entrypoint key `sodium:config_api_user` |
| `diag/` | `FrameClock` (per-frame), `FrameStats`, `StutterDetector`/`StutterMonitor`, `Bench`, `JvmAdvisor`, `StatsReport`, `FellesOptCommand` |
| `diag/GameplayRecorder`, `GameplayCapture` | `/fellesopt record [seconds]`: moving gameplay capture (default 60 s), frame/tick/GC/heap/chunk metrics, text and one-second CSV reports |
| `visibility/` | `OcclusionVolume` (4096-bit set per section), `Raycaster` (voxel DDA), `Hysteresis`, `VisibilityService` (worker thread), `Visibility` (MC glue: chunk load/unload/block change) |
| `culling/EntityCulling`, `NameTagOnly` | Entity decision logic, stats, name-tag-only path |
| `culling/BlockEntityCulling` | Bounded vanilla block-entity renderers, near/global/breaking exemptions, independent frame lifecycle |
| `compat/FakeHaxCompat` | Optional reflection: both cullers stand down during FakeHax Xray |
| `mixin/core/diag/MinecraftFrameMixin` | `Minecraft.runTick` TAIL → frame clock |
| `mixin/culling/visibility/ClientLevelBlockMixin` | `ClientLevel.setBlocksDirty` HEAD → block changes |
| `mixin/culling/entity/*` | `LevelExtractor.extractVisibleEntities` HEAD/TAIL, `isEntityVisible` RETURN, `extractEntity` RETURN; `EntityRenderDispatcher.submit` HEAD (name-tag only); `EntityRenderState` duck field; `EntityRenderer.submitNameDisplay` invoker |
| `mixin/culling/blockentity/*` | Wraps the block-entity extraction call (also works through Sodium's replacement); dispatcher `tryExtractRenderState` HEAD |

Tests: `src/test/java/...` — `CoreTests`, `DiagTests`, `GameplayCaptureTests`, `OcclusionVolumeTests`, `RaycastTests`, `HysteresisTests`,
harness `TestSupport`. Smoke: `src/smoke/java/dev/felle/optimizations/smoke/SmokeClient.java`.

Gameplay recording was added on user request after the block-entity sub-feature. See `docs/gameplay-recording.md`.
It uses the existing frame hook and Fabric client/server tick events, permits camera movement, preserves feature
settings, and cannot overlap the automatic `/fellesopt bench` comparison. Commands: `/fellesopt record` (60 s),
`record 5..600`, `record status`, `record stop` (save partial) and `record cancel` (discard). Reports are saved as
`fellesoptimizations/record-*.txt` plus a matching one-second `.csv` in the game's directory. Remote-server TPS/MSPT
is labelled unavailable; singleplayer records the integrated server's real tick work. No new mixins were added.
The test suite now has 56 checks, including nine MC-free capture cases. Both smoke tasks also run a full minute of
camera movement and check report contents, real client/server samples, cancellation, early stopping and benchmark
mutual exclusion. No jar has been copied into Lunar; user approval is still required for that copy.
Both extended smoke runs passed on 2026-11-15: each one-minute capture retained 1,200 client ticks, 1,200 integrated
server ticks and 180 blocks of real-camera movement. Text reports, CSV files and all eight screenshots were inspected.

---

## 4. How to add a feature (the pattern every phase follows)

1. **Read the 26.3 source** of every method you hook; note exact signature and parameter types.
2. Add the feature in `core/Features.java`:
   ```java
   public static final Feature BLOCK_ENTITY_CULLING = Feature.builder("block_entity_culling", Tier.SAFE)
       .description("...")
       .conflicts(ENTITY_CULLING_MOD)          // mods that make it stand down
       .mixins("culling.blockentity")          // package under dev.felle.optimizations.mixin
       .requires(VISIBILITY)
       .runtimeSwitchable()                    // only if it can be toggled live
       .build();
   ```
   and add it to `Features.ALL`.
3. Put mixins in `mixin/<module>/<feature>/` and list them in `fellesoptimizations.<module>.mixins.json`
   (create the config if new: `"required": false`, `"plugin": "dev.felle.optimizations.core.MixinGate"`,
   `"compatibilityLevel": "JAVA_25"`, `"injectors": {"defaultRequire": 1}`; add it to `fabric.mod.json` `mixins`).
4. Hooks call into a plain class (`culling/BlockEntityCulling` etc.) that checks `feature.active()` first and wraps its
   body in `try { ... } catch (Throwable t) { FEATURE.fail("where", t); }`, falling back to vanilla behaviour.
5. Add counters to `diag/StatsReport` so `/fellesopt stats` shows what it saved.
6. Put pure logic in MC-free classes and test them with a new `*Tests` class registered in `build.gradle`'s test map.
7. Extend `SmokeClient` with an end-to-end scenario that fails loudly.
8. `gradlew build check`, both smoke runs, inspect screenshots, `/fellesopt bench` comparison, commit.
9. Ported code: add file header crediting the source, add an entry to `THIRD_PARTY.md` with licence and source tag/commit.

Verified 26.3 / Sodium facts you will reuse:
- Entity types: `net.minecraft.world.entity.EntityTypes.PIG` (not `EntityType.PIG`).
- `Minecraft.gui.screen()`, `gui.overlay()`; camera `minecraft.gameRenderer.mainCamera()`; `Minecraft.gameDirectory`.
- `ChunkPos` is a record (`x()`, `z()`); `LevelChunkSection.getStates()`, `maybeHas(Predicate)`, `hasOnlyAir()`;
  `PalettedContainer.copy()`; `BlockState.isSolidRender()` = full opaque cube.
- `Minecraft.shouldEntityAppearGlowing(Entity)`; `Entity.noCulling` no longer exists.
- Fabric API 0.165: `ClientCommands.literal/argument`, `ClientChunkEvents.CHUNK_LOAD/UNLOAD`,
  `ClientLifecycleEvents.CLIENT_STARTED/STOPPING`, `ClientPlayConnectionEvents.DISCONNECT`, `ClientTickEvents`.
- Sodium config builders crash the game unless every boolean option has name, tooltip, default, binding **and**
  storage handler; groups need ≥1 option, pages ≥1 group.
- `LevelExtractor.extractVisibleBlockEntities` is **cancelled by Sodium** (`LevelExtractorMixin` replaces it with
  `SodiumWorldRenderer.extractBlockEntities`). Hooking the vanilla loop does nothing when Sodium is present — see Phase 2b.

### Sibling-mod hooks that must keep working (never break them)
- FellesVisuals: `LevelRenderer.submitFeatures` HEAD reads `LevelRenderState.entityRenderStates` (reflections);
  `EntityRenderer.getBlockLightLevel` RETURN (dynamic lights); `ParticleEngine.createParticle` HEAD;
  `Minecraft.pauseGame` HEAD (AFK film keeps playing when tabbed out); `ModelPackRepositoryMixin`; Sodium meshing classes.
  FellesVisuals' AFK film state: `AfkCinematic.active()` *(verify class/package)*.
- FakeHax: `EntityRenderDispatcher.extractEntity` (wraps `createRenderState`), `EntityRenderDispatcher.submit` HEAD,
  plus `Minecraft`, `Hud`, `GuiRenderer`, `Connection` (packet events), `Lightmap.render`. Its PlayerOutline does not
  draw through walls. FreeLook detaches the camera.

---

## 5. Remaining phases, in order

Each phase ends with the **gate**: `gradlew check` passes, both smoke runs pass, the user launches it in Lunar and the
log line `FellesOptimizations features: ... 0 disabled by failure` appears, and `/fellesopt bench` shows no regression.

### Phase 2b — rest of the culling suite (next)
Uses the existing `VisibilityService` (add a new key space per consumer, e.g. `2L << 60 | BlockPos.asLong`-hash).

1. **Block entity culling** (SAFE, conflicts `entityculling`). Implemented as a separate sub-feature; see
   `docs/phase2b-block-entities.md` for verified hooks, conservative renderer bounds and validation status.
   - Problem: with Sodium installed, vanilla `extractVisibleBlockEntities` is cancelled. Options, in order of preference:
     a. **Correction after bytecode verification:** Sodium's public block-entity predicate is evaluated during chunk
        meshing, not each frame, so it is unsuitable for camera-dependent occlusion.
     b. **Verified for both vanilla and Sodium 0.9.2:** inject into `BlockEntityRenderDispatcher.tryExtractRenderState`
        HEAD and return null. Sodium's per-frame `extractBlockEntity` still calls this vanilla dispatcher.
   - Never cull: global objects, `BlockEntityRenderer.shouldRenderOffScreen()` (verified: no argument), anything being
     broken, objects within 2.5 blocks of the tested box, and unknown/unbounded renderers. Both cullers also stand down
     during FakeHax Xray so transparent walls cannot hide objects.
   - No renderer bounding-box API exists in 26.3. Verified bounded vanilla models use a cube expanded by one full
     block on every side; unknown or replaced renderers pass through. See the documented whitelist.
   - Smoke: hidden/visible chest and sign, global beacon, nearby chest, independent toggle, breaking/recovery,
     wall changes, Xray/recovery in the full stack, and an uncapped 256-chest benchmark.
   - Visibility now has separate consumer maps that preserve all 64 position bits instead of OR-ing namespaces
     into packed block positions. Unit checks increased from 43 to 47. The worker is now bounded to 20 Hz:
     per-frame publication no longer bypasses its intended 50 ms interval.
2. **Particle culling** (SAFE for occlusion + distance; budget is VISUAL).
   - Hook next to vanilla's frustum test in `QuadParticleGroup.extractRenderState` *(verify class and method)*.
   - Occlusion: per-particle ray casts are too expensive. Use a coarse test: cache visibility per **chunk section**
     (ray to the section's centre/corners through the service, key space `3L<<60 | section key`) and skip particles in
     hidden sections. Distance: skip particles beyond a configurable distance (default = vanilla, i.e. off).
   - Budget (VISUAL, off): cap rendered particles per frame, nearest first.
   - Do not touch `ParticleEngine.createParticle` (FellesVisuals hooks it).
3. **Leaf and item-frame culling** (VISUAL, conflicts `moreculling`), ported from **More Culling** (LGPL — confirm the
   26.3 version's licence and source tag first, credit in `THIRD_PARTY.md`).
   - Leaves: inner leaf faces hidden when surrounded by leaves. With Sodium this goes through Sodium's block-face culling
     path — check whether Sodium exposes a hook; if the only route is one of the three forbidden Sodium classes, drop it.
   - Item frames: skip rendering the frame (and the item) when behind the wall it hangs on (dot product of view
     direction and frame facing), using the entity culling path.

### Phase 3 — frame pacing and redundant work
1. **Idle/unfocused throttle** (SAFE, conflicts `dynamic_fps`). Vanilla `com.mojang.blaze3d.platform.FramerateLimitTracker`
   already throttles when minimized/AFK (`getFramerateLimit`, `getThrottleReason`). Add: an unfocused-window limit
   (default e.g. 30 fps), optional audio ducking when unfocused (VISUAL or separate toggle). Inject at
   `FramerateLimitTracker.getFramerateLimit` RETURN.
   - **Must stand down** while `FellesOptApi.throttleInhibited()` is true, and while FellesVisuals' AFK film or cinema
     stage is running: add `compat/FellesVisualsCompat` that reflects on FellesVisuals' `AfkCinematic.active()`
     *(verify)* only if `fellesvisuals` is loaded. The film deliberately keeps playing when tabbed out.
2. **Render-state pooling** (SAFE, only if measurements show allocation pressure). Every entity gets a new
   `EntityRenderState` per frame via `EntityRenderer.createRenderState`. Pooling requires a full reset of every field;
   FakeHax wraps `createRenderState` in `extractEntity`, so keep its wrapper working. Measure first (allocation rate via
   JFR or `/fellesopt` counters); drop if no gain.
3. **Distant entity reuse** (VISUAL): entities beyond N blocks re-extract every 2–4 frames, reusing last state.
4. **Frame governor** (VISUAL): holds a target frame time by scaling particle budget and entity distance.
5. **Audit BadOptimizations (MIT) and ImmediatelyFast** against 26.3: port only backend-neutral items that still
   measure (e.g. caching of light/sky computations, avoiding redundant per-frame work). Document each item: kept/dropped
   and why, in `docs/audit-phase3.md`.

### Phase 4 — memory
Audit **FerriteCore (MIT)**, **ModernFix (LGPL)** and leak-fix mods against 26.3. Port deduplication (e.g. model/
blockstate property maps, quad data) and leak fixes that still apply. **No resource-loading or class-loading changes**
(they break Lunar). Measure heap after loading the same world (add `/fellesopt heap` that forces GC and prints used heap).
Conflicts: `ferritecore`, `modernfix`.

### Phase 5 — simulation (Lithium port) — the largest phase
Lithium 0.26.2 exists for 26.3 (LGPL). Port into `sim/` in slices, each its own sub-feature, the whole module standing
down if `lithium` is installed. Order:
1. Math, shapes and collection caches (client and integrated server)
2. Entity collisions and movement
3. Block entity ticking and hopper sleeping
4. Mob AI, points of interest, pathfinding
5. World and chunk internals, explosions

Each slice needs a **parity test**: same test world, fixed number of ticks, slice on vs off → identical state
(compare entity positions, block states, inventories). Build a `parity` source set with a headless integrated-server
harness. Lithium uses `@Overwrite` in places: rewrite those as `@Inject`/MixinExtras or skip them (rule 5). Many
Lithium mixins target the server; they apply to the integrated server in singleplayer.

### Phase 6 — singleplayer world
Noise/world-generation speedups without touching the chunk threading model (no C2ME-style rewrites), and autosave
smoothing so the five-minute save no longer hitches (spread chunk saving over ticks). Measure with chunk generation
rate and the stutter detector (add an "autosave" tag).

### Phase 7 — block entities as chunk geometry
Port **Enhanced Block Entities** (LGPL): chests, shulker boxes, beds, bells, sign boards become static chunk geometry,
switching back to the animated renderer only while moving (lid opening). Use Sodium's `BlockEntityRenderPredicate` to
suppress the block-entity renderer. **The predicate runs at chunk-mesh rebuild time in 0.9.2, not every frame:**
animation switching must account for that. Careful with FellesVisuals' `ModelPackRepositoryMixin` (it injects model packs).
Conflicts: `enhancedblockentities`.

### Phase 8 — network, experimental, aggressive
- **Krypton** client-relevant parts (LGPL): faster varint/compression handling, added as Netty pipeline handlers so
  FakeHax's packet events on `Connection` are untouched. Conflicts: `krypton`.
- **HUD rate limiting** (Exordium-style), experimental, off by default — collides with three HUD owners, so very careful.
- **Singleplayer chunk sharing** between client and integrated server (experimental).
- **Activation range** and similar behaviour-changing ideas: AGGRESSIVE tier, opt-in.
- **Iris compatibility** (added after planning): if Iris is installed, skip entity/block-entity culling during Iris'
  shadow pass (or turn culling off while a shader pack is active), so hidden mobs keep their shadows.

---

## 6. Rough progress

| Phase | Status | Share of total work (estimate) |
|---|---|---|
| 0 Skeleton + Lunar | done | ~2% |
| 1 Core framework | done | ~10% |
| 2 Culling | entities done; block entities implemented (Lunar gate pending); particles, leaves/frames left | ~15% (estimate) |
| 3 Frame pacing | not started | ~10% |
| 4 Memory | not started | ~8% |
| 5 Lithium port | not started | ~30% |
| 6 Singleplayer world | not started | ~8% |
| 7 Block entities as geometry | not started | ~8% |
| 8 Network/experimental | not started | ~9% |

Overall ≈ 18% done (estimate by effort, not measured).

---

## 7. Working agreements with the user
- Ask before installing software, downloading files, or copying into the Lunar folder.
- Say plainly what was verified by running it, what was not, and what needs the user's Lunar test.
- The user tests in Lunar and sends screenshots of `/fellesopt stats` and `/fellesopt bench`; bench reports are in
  `C:\Users\felix\AppData\Roaming\.minecraft\fellesoptimizations\`.
- Benchmarks are only meaningful in busy scenes (villages, server spawns, farms); run them 2–3 times.
