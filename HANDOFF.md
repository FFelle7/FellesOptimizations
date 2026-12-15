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
| `core/Setting` | Number settings (`"settings"` in the config), clamped, editable with `/fellesopt set` |
| `culling/ParticleCulling`, `SignSides`, `SignTextCulling`, `HologramFastPath`, `EntityBudget`, `BudgetSelect` | Section 5b culling features |
| `render/ParticleLightCache`, `DroppedItemLod` | Section 5b render features |
| `sim/ClientTicks`, `ClientPushSkip`, `HiddenEntityTicks`, `WorkerPriority`, `GovernorPolicy`, `ServerGovernor`, `SpiralIterator`, `Pregen` | Section 5b tick, thread and singleplayer features |
| `diag/PerformancePreset` | `/fellesopt preset` |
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

## 5b. Gap-analysis batch (2026-11-16)

A gap analysis against every optimization mod listed 29 methods missing from this plan (full table in the plan file
`C:\Users\felix\.claude\plans\look-what-we-discussed-tidy-raven.md`). The user dropped item 5 (testing the Vulkan
renderer) and asked for everything buildable now. Built in this batch, all original code, each its own runtime-switchable
feature with its own mixin package:

| Feature | Tier | Hook (verified against 26.3) | Notes |
|---|---|---|---|
| `client_push_skip` | SAFE | `LivingEntity.pushEntities` HEAD | On the client `EntitySelector.pushableBy` keeps only the local player, and the local player's own scan excludes itself. So the scan is skipped exactly when the local player's box does not intersect the pusher's box: identical result. |
| `particle_light_cache` | SAFE | `Particle.getLightCoords` HEAD/RETURN | One lookup per particle per block per client tick (`sim/ClientTicks`). Subclasses calling `super` get the cached base value. |
| `particle_culling` | SAFE | `ParticleEngine.extract` HEAD/TAIL, `@WrapOperation` on `Frustum.pointInFrustum` in `QuadParticleGroup.extractRenderState` | Visibility per block (box widened 0.25), `ConsumerKey.PARTICLE`. Blocks within 3 blocks of the camera never culled. Does not touch `createParticle` (FellesVisuals). |
| `sign_text_culling` | SAFE | `AbstractSignRenderer.extractRenderState` TAIL (full descriptor) | `SignSides`: drops the far side only when the camera is ≥ 0.3 blocks off the board plane and within 60° of its normal; a unit test proves every sight line to the dropped text passes through the board. Convention checked against vanilla `getSlotPlayerIsFacing`. |
| `sign_text_distance` | VISUAL | same method, separate mixin | Setting `sign_text_distance` (32). |
| `hologram_fast_path` | SAFE | existing `extractEntity` RETURN marker | Invisible armour stands with no equipment, no fire, leash, outline, glow or shadow, invisible to the player, go down the name-tag-only path. Requires `entity_culling` (it owns the marker and submit hook). |
| `dropped_item_lod` | VISUAL | `ItemEntityRenderer.extractRenderState` TAIL | `count = 1` beyond `dropped_item_lod_distance` (16). |
| `entity_budget` | VISUAL | `LevelExtractor.extractVisibleEntities` HEAD/TAIL, `isEntityVisible` RETURN | Nearest `entity_budget` (150) in-frustum entities; players, camera vehicle, bosses, leashed, glowing and API-exempt entities always draw. Relies on entity culling's RETURN injector running first (same config, listed first). |
| `hidden_entity_ticks` | VISUAL | `@WrapOperation` on `Entity.tick()` in `ClientLevel.tickNonPassenger` | `commonTick()` (old pos, interpolation, tick count) still runs every tick, so positions stay exact. Only mobs culled last frame and ≥ `hidden_entity_tick_distance` (16) away; every `hidden_entity_tick_interval` (4) ticks, spread by entity id. |
| `worker_priority` | SAFE | none (thread scan every 60 client ticks) | `Worker-Main-*` threads at NORM go to NORM-1; anything set by someone else is left alone. Not measurable with the static bench: needs a generation-heavy recording. |
| `server_governor` | AGGRESSIVE | Fabric `ServerTickEvents.END_SERVER_TICK` | Integrated server only. `GovernorPolicy`: > 45 ms for 5 s lowers one step, < 30 ms for 20 s raises one step, 10 s cooldown, floor `server_governor_min_distance` (5), never above the player's option. Vanilla only re-applies the option when it changes, so the value sticks. |
| `/fellesopt pregen <radius> / stop / status` | command | `addTicketAndLoadWithRadius` | Own unregistered `TicketType(6000, FLAG_LOADING)`: not persisted, never equal to a vanilla type, removed as each chunk completes. **Do not use `PLAYER_LOADING`**: `DistanceManager` special-cases it and the throttler could stall player loading. Pauses while ticks average > 40 ms; `pregen_parallel` (8) in flight. |
| `/fellesopt preset [apply/undo]` | command | vanilla `Options` | Entity shadows off, biome blend ≤ 1, simulation distance ≤ 8, idle FPS limit = AFK. Undo file `config/fellesoptimizations-preset-undo.json`. |

Verified on 2026-11-16 (nothing copied into Lunar yet; the user's Lunar test is still owed):
- `gradlew build check`: 69 checks pass (new `CullingLogicTests`, `SimTests`, settings and registry cases in `CoreTests`).
- `runSmokeClient` and `runFullStackSmokeClient` both PASS, 0 disabled by failure. New stages cover every feature above:
  hidden particle cluster culled while the visible one never is, the sign's back text dropped, the hologram on the fast
  path, push scans skipped (and kept for a pig touching the player), budget 2 hiding the third-nearest entity, the hidden
  pig's tick throttled with its position intact, the far stack drawn once, the governor steering without lowering a fast
  world, `pregen 2` finishing 25 chunks, and `preset apply/undo` restoring the options. Screenshots inspected.
- Benchmarks in the smoke scene (few entities and particles) show no measurable change for the new features: Sodium dev
  client particle culling +1.8%, light cache -0.1%; full stack all within ±0.1% except block entities +2.6%. These
  features target crowded scenes (mob farms, particle-heavy areas, sign walls, hologram hubs) that the smoke scene does
  not contain. **Still to do: a crowded-scene measurement** (or the user's Lunar bench in such a place) before claiming gains.

Also new: number settings (`core/Setting`, `"settings"` in the config file, `/fellesopt settings`, `/fellesopt set <key> <value>`);
`/fellesopt bench` now benchmarks the features that are on, `bench all` everything switchable, `bench <feature>` one.
The command's chat output now hops to the render thread (pre-generation reports from the server thread).

### Backlog (not built yet), placed by phase
Items marked *(verify)* were not checked against the 26.3 sources.

- **Phase 2b:** particle collision skip for particles in hidden blocks (VISUAL; wrap `Entity.collideBoundingBox` in
  `Particle.move`, verified to exist); leaf and item-frame culling (already planned); block-shape face culling from More
  Culling (needs a Sodium hook outside the three forbidden classes) *(verify)*.
- **Phase 3:** crowd detail levels for far players and mobs at render-state level, never touching player layers
  (FellesVisuals owns them) *(verify)*; render-resolution scaling *(verify; interacts with FellesVisuals' post effects)*;
  spreading incoming chunk packets over frames (`PacketProcessor.processQueuedPackets`, `ChunkBatchSizeCalculator` aims
  at ~7 ms per batch; experimental); reusing unchanged block-entity render states *(verify)*; map atlas (vanilla uses one
  texture per map) *(verify)*; fewer ambient block samples per tick (`ClientLevel.animateTick`, 2 × 667 samples; VISUAL);
  duplicate-sound throttling *(verify)*; GC stutter tagging on Lunar (sub-ms pauses read as 0) and a tested JVM profile.
- **Phase 5:** XP orb and item merging (AGGRESSIVE) *(verify)*; idle block-entity client ticks *(verify)*; faster redstone
  wire after Alternate Current, AGGRESSIVE because update order differs (26.3 has `RedstoneWireEvaluator` and an
  experimental evaluator already) *(verify licence)*.
- **Phase 6:** idle and ahead-of-travel pre-generation on top of `sim/Pregen`; faster structure layout (Structure Layout
  Optimizer) *(verify licence)*; structure search off the main thread (Async Locator) *(verify licence)*; background save
  on quit.
- **Phase 8:** preparing entity render states on worker threads (research only; may prove impossible).
- **Dropped by the user:** testing the Vulkan renderer that 26.3 ships.

---

## 5c. Crowd profile: 250 Carpet-F bots (2026-11-17)

Tooling: `./gradlew runPlayersProfileClient` (scene `src/smoke/.../PlayersProfile.java`, run dir `run-players/` with the
full-stack jars plus `Carpet-F-1.0.0.jar` from `E:\Minecraft-Mods-Plugins\Carpet-F\build\libs`) starts
`/botffa diamond t3 250 48 true`, watches from a fixed spectator camera 10 blocks above the surface, records 30 s with JFR
and 20 s with `/tick freeze`. Analyse with `java tools/JfrTop.java <file.jfr> "Render thread"` (`-Dunder=<method>`,
`-Dcallers=<m1,m2>`). The test-world preset's surface is y = 4; the scene reads it from the heightmap.

Result in the dev client (~220 players in view, 1280x720): 59 FPS fighting, 66 FPS with the server frozen, so the client's
own work is ~15 ms per frame and CPU-bound (render thread native/GPU wait samples ~4%). The user's Lunar recording
(`record-20261117-134553-*`) shows the same 60-120 FPS band; its 1% low of 30 FPS is Lunar's unfocused-window cap, and
its integrated server ran 80-90 ms ticks (singleplayer contention).

Render-thread share of a 16.8 ms frame:
| Area | Share |
|---|---|
| Model vertex building (`ModelFeatureRenderer`: player bodies, armour, glint passes) | 22.4% (`ModelPart.render` 16%, `setupAnim` ~3%) |
| Held-item vertex building (`ItemFeatureRenderer`, generated item models with per-pixel edge quads) | 11.8% |
| Vertex upload (`StagedVertexBuffer.upload`, scales with vertex count) | 8.8% |
| Entity extraction (`AvatarRenderer.extractRenderState` 7%) | 10.4% |
| Submit and layers (armour layer 3%) | 8.8% |
| Name tags (text build 3.6% + submit 1.7%) | ~5% |
| Client tick (remote players 2.8%, particles 1.3%, packets 2.8%) | 9.9% |
| FellesVisuals (kill effects 2.7%, water/surface ticks 4%, cape lookups in `getSkin`) | 13.3% |
| Locator bar (one icon per player; GUI overlap search is quadratic) | 2.8% (27% of a frame when nothing else is drawn) |

Facts checked against 26.3 / Sodium 0.9.2 for the follow-up work:
- Item pipelines (`ITEM_CUTOUT`, `ITEM_CUTOUT_GLINT`, `_SPECIAL`) keep the default `cull = true`; entity and armour pipelines
  set `withCull(false)`. So back-facing item quads are discarded by the GPU anyway.
- Sodium's `EntityRenderer.emitQuads` only checks a static per-cuboid face mask (`ModelCuboid.shouldDrawFace`), no
  camera-dependent back-face test.
- Locator dot and arrow sprites (`hud/locator_bar_dot/*`, `locator_bar_arrow_*`) have only alpha 0 or 255, so an icon is
  pixel-exactly hidden by a later identical sprite at the same position. Neither FellesVisuals nor FakeHax touches `LocatorBar`.
- `ClientWaypointManager.forEachWaypoint` re-sorts every waypoint each frame with a comparator that allocates `Vec3`s.

---

## 6. Rough progress

| Phase | Status | Share of total work (estimate) |
|---|---|---|
| 0 Skeleton + Lunar | done | ~2% |
| 1 Core framework | done | ~10% |
| 2 Culling | entities, block entities, particles, sign text, holograms, budget done; leaves/frames left | ~15% (estimate) |
| 3 Frame pacing | not started (5b added item LOD, light cache, hidden ticks, worker priority) | ~10% |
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

## 8. Extra settings and Optimize (2026-11-17)

The user requested Sodium Extra-style particle controls and an Optimize button. Implemented under Sodium's
FellesOptimizations pages: Performance (Optimize/Undo), Particles (master, block debris, pickup animation and all
registered types), Features, and Tuning (all existing numeric settings). The particle controls preserve vanilla
defaults and hook the private provider lookup, direct add, and tracking emitters, leaving FellesVisuals' createParticle
hook unchanged. All code is original. Config adds `effects` and `disabled_particles` alongside existing fields.

`PerformancePreset` now covers vanilla, Sodium and this mod's performance settings. `OptimizationPolicy` chooses a
CPU/RAM/heap/GPU heuristic; this is not a benchmark-proven optimum. Optimize saves an atomic undo snapshot first,
retains the first snapshot across repeated clicks, respects conflict/failure/safe-mode gates, and refreshes Sodium's
bindings. `/fellesopt optimize` applies it; existing `preset`, `preset apply` and `preset undo` remain available.
See `docs/settings-and-optimize.md` for exact scope, policy and implementation.

Validation: offline build and **78 checks pass**; focused Sodium-only and full-stack settings smoke passes, including
main-menu use, particle re-enabling, pending UI edits, repeated Optimize and complete Undo. Run focused checks with
`-PsettingsSmoke` on either smoke task. Screenshots were inspected. Full broader smoke runs also exercised the new
checks successfully but failed the separate model/item face-skipping pixel comparison (153 pixels with Sodium,
1,400 with the full stack); the pre-existing uncommitted renderer implementations were left unchanged. Preserve that
limitation when reporting verification. No jar was copied into Lunar. The pre-existing unrelated working-tree changes
remain present.
