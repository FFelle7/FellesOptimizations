# FellesOptimizations: one optimization mod for Minecraft 26.3 (Fabric, Lunar Client)

For the current build, measured bottlenecks and next implementation milestones, see the [17 November optimization roadmap](docs/optimization-roadmap-26.3.md).

## Context

The goal is to run exactly five mods in Lunar Client on 26.3: Sodium, Sodium Extra, FakeHax, FellesVisuals, and this one. FellesOptimizations has to replace every other optimization mod, built in `E:\FellesOptimizations` (empty today).

Decisions already made:

- You play servers and singleplayer equally, so client work comes first and simulation and world work follow as full phases.
- Code may be ported from open-source mods where the licence allows. The mod is therefore LGPL-3.0 with a credits file.
- C2ME is out: it does not work in Lunar.

What I verified while planning:

- **Toolchain** (same as your other two mods): Loom `net.fabricmc.fabric-loom` 1.19.3, Gradle 9.8.2, Minecraft 26.3 with Mojang names, Fabric Loader 0.20.1, Fabric API 0.165.0+26.3, Java 25. Lunar's Sodium build is `sodium-fabric-0.9.2+mc26.3.jar`, already in `E:\Minecraft-Mods-Plugins\Felles-Visuals\libs`.
- **26.3 already ships a Vulkan backend** (`com.mojang.renderpearl.backend.vulkan`). Anything that touches OpenGL directly is a dead end.
- **Vanilla already does some of this.** `FramerateLimitTracker` throttles when minimized or AFK. `Lightmap.render` only re-uploads when `needsUpdate` is set. `StateHolder` already stores neighbours compactly. Particles are already frustum-tested.
- **Vanilla still wastes work here.** Every entity and block entity gets a freshly allocated render state every frame (`EntityRenderer.createRenderState`, `BlockEntityRenderDispatcher.tryExtractRenderState`), visible or not behind walls.
- **FakeHax does not draw through walls** (`PlayerOutline` uses its own occlusion test), so entity culling is compatible with it.
- **Lithium 0.26.2 exists for 26.3**, so there is current source to port.

## Ground rules

1. **Backend-neutral.** Hook the extract and submit stages, never GL or Vulkan calls.
2. **Hands-off zones.** FellesVisuals, FakeHax and Lunar own these, so we add nothing there: sky, fog, clouds, weather, lightmap contents, camera, HUD, GUI, fonts, player layers and capes, title screen. We add no mixins to the three Sodium classes FellesVisuals already patches (`RenderSectionManager`, `ChunkBuilderMeshingTask`, `ChunkMeshBufferBuilder`).
3. **Three tiers.** SAFE looks and behaves exactly like vanilla and is on by default. VISUAL changes the look slightly and is off by default. AGGRESSIVE changes behaviour and is off by default.
4. **Every feature is isolated.** Own mixin package, own toggle, switches itself off if the original mod is installed, and can never crash the game on its own (see Core).
5. **Composable mixins only.** `@Inject` and MixinExtras wrappers; no `@Overwrite` or `@Redirect` in our own code.
6. **Measure or drop.** A feature ships only if the built-in benchmark shows a gain. Anything vanilla 26.3 already does is dropped.
7. **Real camera position.** All visibility tests use `Camera.position()`, because FellesVisuals' AFK and cinema cameras and FakeHax's FreeLook detach the camera from the player.

## What "everything" maps to

| Source mod | State in 26.3 | What we do | Phase |
|---|---|---|---|
| Entity Culling | Licence forbids copying | Original rewrite on a shared visibility service | 2 |
| More Culling, Cull Leaves | LGPL | Port leaf and item-frame culling; block-face culling stays Sodium's | 2 |
| Particle culling mods | — | Original: distance, occlusion, budget | 2 |
| Dynamic FPS | Partly vanilla | Add unfocused limit, inhibitors, audio ducking | 3 |
| BadOptimizations | MIT, partly obsolete | Audit each item; port only what still measures | 3 |
| ImmediatelyFast | Mostly GL-era | Audit; port only backend-neutral pieces | 3 |
| FerriteCore | MIT, partly vanilla now | Port the deduplication that still measures | 4 |
| ModernFix, Modernica, leak-fix mods | LGPL | Leak fixes and safe deduplication only; no resource or class-loading changes (those break Lunar) | 4 |
| Lithium | LGPL, 0.26.2 for 26.3 | Port in slices with parity tests | 5 |
| C2ME | Incompatible with Lunar | Excluded. Noise speedups and autosave smoothing instead, no threading rewrite | 6 |
| ScalableLux, Starlight | Same risk class as C2ME; Starlight obsolete | Excluded | — |
| Enhanced Block Entities | LGPL | Port, using Sodium's official `BlockEntityRenderPredicate` API | 7 |
| Krypton | LGPL | Port the client-relevant parts | 8 |
| Exordium (HUD rate limit) | Collides with three HUD owners | Experimental, off by default | 8 |
| LazyDFU, Smooth Boot, Fastload | Obsolete in 26.x | Nothing to do | — |
| Sodium Extra | Kept as its own mod | We do not duplicate its toggles | — |
| Paper-style ideas (activation range) | Changes behaviour | AGGRESSIVE tier, opt-in | 8 |

## Project layout

Created in `E:\FellesOptimizations` (mod id `fellesoptimizations`, package `dev.felle.optimizations`, `"environment": "client"`):

- `build.gradle`, `settings.gradle`, `gradle.properties`, Gradle wrapper, `libs/sodium-fabric-0.9.2+mc26.3.jar`: modelled on `E:\Minecraft-Mods-Plugins\Felles-Visuals\build.gradle` (same versions, Sodium as `compileOnly` plus `localRuntime`, never bundled).
- `src/main/resources/fabric.mod.json` plus one mixin config per module: `fellesoptimizations.<core|culling|render|pacing|memory|sim|world|blockentity|network>.mixins.json`.
- `src/main/java/dev/felle/optimizations/`
  - `core/`: `Feature`, `Features`, `FeatureConfig`, `MixinGate` (the mixin plugin), `CrashGuard`, `LunarEnv`
  - `api/FellesOptApi`: cull exemptions and throttle inhibitors for sibling mods
  - `visibility/`, `culling/`, `pacing/`, `render/`, `memory/`, `sim/`, `world/`, `blockentity/`, `network/`
  - `diag/`: stats, stutter attribution, benchmark, JVM advisor
  - `compat/`: `FellesVisualsCompat`, `FakeHaxCompat`, `SodiumOptionsPage`
  - `mixin/<module>/`
- `src/test/`: dependency-free executable tests wired into `check`, the same pattern FellesVisuals uses.
- `src/smoke/`: an automated dev client run, the same pattern as FellesVisuals' `smokeClient`.
- `THIRD_PARTY.md`, `LICENSE` (LGPL-3.0), `.gitignore`, `git init`.

Reused from the sibling mods:

- Build file and smoke-run pattern: `Felles-Visuals\build.gradle`.
- "Only apply when Sodium is present" plugin: `Felles-Visuals\src\main\java\dev\felle\visuals\mixin\sodium\SodiumMixinPlugin.java`.
- Lunar detection: `detectLunar()` in `Felles-Visuals\src\main\java\dev\felle\visuals\menu\MenuSettings.java` (line 73), copied into `core/LunarEnv`.

## Phases

Each phase ends with the same gate: `gradlew check` passes, the smoke run passes with all four other mods loaded, a manual launch in Lunar shows no feature disabled by failure, and the benchmark shows no regression.

### Phase 0: skeleton and Lunar gate
An empty mod that logs one line, built and loaded in Lunar 26.3 next to the other four. Nothing else is built until this works.

### Phase 1: core framework
- **Feature registry:** id, tier, default, and the mod ids that make it stand down (`lithium`, `entityculling`, `moreculling`, `dynamic_fps`, `ferritecore`, `badoptimizations`, `immediatelyfast`, `krypton`, `enhancedblockentities`).
- **Mixin gate:** reads `config/fellesoptimizations.json` before any game class loads and skips a feature's mixins when it is off or conflicted. A feature's logic only runs if every one of its mixins applied, so a half-applied feature stays inert.
- **Crash guard:** a boot marker file; if the last launch died before reaching the menu, the next one starts with only SAFE features and says so in the log.
- **Options page** inside Sodium's settings through `net.caffeinemc.mods.sodium.api.config.ConfigEntryPoint`, showing each feature's tier and why it is off if it is.
- **Diagnostics:** `/fellesopt stats` (what each feature culled or saved), stutter attribution (frame spikes tagged as GC, chunk work, autosave), `/fellesopt bench` (alternates each feature on and off at a fixed camera and writes mean and 1% low frame times to a report file), and a JVM advisor that only prints suggestions.
- **Compat API:** `FellesOptApi.exemptFromCulling(...)` and `FellesOptApi.inhibitThrottle(...)`.

### Phase 2: culling suite
- **Visibility service:** one occlusion volume (solid-cube bitsets per chunk section, updated on chunk load and block change), one worker thread casting rays from the camera to each target's box, shared by every consumer. A target becomes visible immediately, hidden only after two hidden results, and stale results count as visible, so a stalled worker can never hide anything.
- **Entities:** hook `LevelExtractor.isEntityVisible`. Never culled: the camera entity and its vehicle, glowing entities, bosses, anything exempted through the API. A hidden player whose name tag vanilla shows through walls keeps a name-tag-only path.
- **Block entities:** hook `BlockEntityRenderDispatcher.tryExtractRenderState`. Never culled when globally rendered (beacons) or being broken.
- **Particles:** hook `QuadParticleGroup.extractRenderState` next to vanilla's frustum test for distance and occlusion; optional budget (VISUAL).
- **Leaves and item frames:** ported from More Culling (VISUAL, since inner leaf faces disappear).

### Phase 3: frame pacing and redundant work
- **Idle throttle:** extend `FramerateLimitTracker` with an unfocused limit and optional audio ducking. It stands down while FellesVisuals' AFK film or cinema stage is running (`compat/FellesVisualsCompat` reads `AfkCinematic.active()`), because that film deliberately keeps playing when you tab out.
- **Render-state pooling:** reuse render state objects instead of allocating one per entity per frame. Only if stutter attribution shows it matters, since every state must be fully reset.
- **Distant entity reuse** (VISUAL): far entities re-extract every few frames.
- **Frame governor** (VISUAL): holds a target frame time by scaling particle budget and entity distance.
- **Audit of BadOptimizations and ImmediatelyFast** against the 26.3 sources; port what survives the measure rule.

### Phase 4: memory
Audit FerriteCore, ModernFix and the leak-fix mods against 26.3, then port the deduplication and leak fixes that still apply. Measured as heap after loading the same world.

### Phase 5: simulation (Lithium port)
Lithium 0.26.2 ported into `sim/` in slices, each a sub-toggle, the whole module standing down if real Lithium is installed:
1. Math, shapes and collection caches (both client and integrated server)
2. Entity collisions and movement
3. Block entity ticking and hopper sleeping
4. Mob AI, points of interest, pathfinding
5. World and chunk internals, explosions

Each slice needs a parity test: the same test world run for a fixed number of ticks with the slice on and off must produce identical state.

### Phase 6: singleplayer world
Noise and world-generation speedups without touching the chunk threading model, and autosave smoothing so the five-minute save no longer causes a hitch.

### Phase 7: block entities as chunk geometry
Port Enhanced Block Entities: chests, shulker boxes, beds, bells and sign boards become static chunk geometry and switch back to the animated renderer only while moving. Needs care with FellesVisuals' model-pack hook (`ModelPackRepositoryMixin`).

### Phase 8: network, experimental and aggressive
- Krypton's client-relevant parts, added as network handlers so FakeHax's packet events on `Connection` are untouched.
- HUD rate limiting, off by default.
- Singleplayer chunk sharing between client and integrated server (experimental).
- Opt-in behaviour-changing features (activation range and similar).

## Risks

- **The Lithium port is the largest item by far** (hundreds of mixins). It may stay partial; each slice is useful on its own.
- **Lunar is closed-source.** A feature that passes in the dev client can still fail there, which is why every phase ends with a Lunar run and why features can be dropped per environment.
- **Ported code must be re-synced** for every Minecraft version. 26.4 makes Vulkan the default; rule 1 is what keeps this mod alive across that change.
- **"Better than all of them" is a benchmark result, not a promise.** The benchmark exists so we can tell.

## To confirm during implementation

- Licence text and 26.3 source tag of each mod before any code is copied.
- The entrypoint key for Sodium's config API (read it from the Sodium Extra 26.3 jar).
- The Lunar mods folder for 26.3 on this machine.

## Verification

- `gradlew check`: unit tests for raycasting, the occlusion volume, hysteresis, config parsing, the governor.
- `gradlew runSmokeClient`: boots the dev client with Sodium, loads a test world, switches every feature on and off, fails if any mixin did not apply.
- Full-stack dev run: the FellesVisuals, FakeHax and Sodium Extra jars in `run/mods`.
- Visual parity: fixed-camera screenshots with each SAFE feature on and off must match.
- Simulation parity: the world-state comparison described in Phase 5.
- Lunar: copy `build/libs/FellesOptimizations-<version>.jar` into Lunar's 26.3 mods folder, launch with the other four, check the log for the feature summary line, run `/fellesopt bench`.

## Execution

- **Fable 5.2 only plans.** All building runs on Opus 5.5 at medium effort, in a separate session started from this one.
- On approval, this session starts that Opus session with a full brief and does no building itself.
- First build session: Phases 0 and 1, then the entity part of Phase 2. Each later phase is its own Opus session.
- The build session saves a copy of this plan as `PLAN.md` in `E:\FellesOptimizations`.
