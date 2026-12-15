# Extra settings and Optimize

The current **Optimize** button and `/fellesopt optimize` select Lossless. They preserve Minecraft and Sodium graphics settings and restore ordinary particle eligibility in Felles. **Near-identical**, **Competitive** and **Emergency** are explicit buttons and command choices under `/fellesopt preset apply`. The hardware heuristic and graphics reduction described below now belong to **Emergency**.

Existing client installations save their Felles configuration before migrating. When an old preset snapshot identifies a recoverable graphics value, migration restores it only if the current value still matches the legacy applied value. `/fellesopt preset undo-migration` restores the saved Felles configuration for the next launch and restores the captured Minecraft and Sodium options when available. `/fellesopt preset undo` is the ordinary profile Undo.

## Original Optimize behavior

Open **Video Settings → FellesOptimizations** (Sodium's settings UI):

- **Performance:** Optimize and Undo optimization buttons.
- **Particles:** master switch, block debris, pickup animation, and individual switches for every registered particle
  type, including particles registered by other mods. Sodium's search can find a type by name. Apply changes using
  the normal Apply button. Switching the master off keeps individual selections for later.
- **Features:** existing safe, visual and aggressive optimization toggles.
- **Tuning:** all existing distance, entity-budget, hidden-tick, locator and pre-generation values, previously
  editable only with `/fellesopt set` or in JSON.

Particle settings preserve vanilla effects by default. Changes clear existing particles so a disabled effect stops
immediately. The original 26.3 hooks use `ParticleEngine.makeParticle` (before provider allocation), `add` (direct
particles such as block debris and pickups), and both `createTrackingEmitter` overloads. FellesVisuals' hook into
`createParticle` is unchanged. Effects drawn through another mod's own renderer are outside the particle engine.
The hooks are isolated in `render.particlesettings`, use the feature failure guard, and do not call a graphics backend.
With no disabled types, the provider hook avoids particle identifier lookup and string allocation.

Optimize uses a **hardware heuristic**, not an automatic benchmark or a promise of the highest possible FPS.
It reads logical CPU count, total physical RAM, the JVM's maximum heap and the active rendering device's type.
For OpenGL devices reported as OTHER, known GeForce/Quadro/RTX, Radeon RX/Pro and discrete Arc A/B names are recognized;
software rasterizer names are also detected. Unavailable GPU information stays conservatively shared/unknown. It selects these caps:

| Profile | Conditions | View chunks | Simulation chunks | Entity distance | Entity budget |
| --- | --- | --- | --- | --- | --- |
| Low-resource | Software GPU, ≤4 CPU threads, ≤2 GiB heap, or ≤8 GiB physical RAM | 6 | 5 | 50% | 64 |
| Balanced | Shared/unknown GPU, ≤8 CPU threads, or ≤4 GiB heap | 8 | 5 | 75% | 128 |
| High-capacity | Other detected hardware | 12 | 6 | 100% | 192 |

Already-lower vanilla view, simulation and entity distances stay lower. All available mod optimizations are enabled,
including visual changes and the singleplayer simulation governor; conflicts, failed features and safe mode remain
respected. All tuning values have an explicit policy. Particles, shadows, clouds, smooth lighting, fancy leaves,
transparency effects, vignette, chunk fade, filtering and menu blur are reduced or disabled. Biome blend is zero,
VSync is off and the foreground FPS limit is unlimited (vanilla's 260 setting). Four mipmap levels are retained for
texture bandwidth and distant rendering. Sodium uses automatic worker selection, deferred chunk updates, visible-only
texture animation, all its visibility optimizations, and reduced fluid/sorting detail. Renderer workarounds, graphics
backend, display resolution, controls, audio, resource packs and other mods' private settings are not modified.

The Optimize button first applies pending edits, then saves the original covered settings atomically to
`config/fellesoptimizations-preset-undo.json` **before** making changes. Repeated Optimize clicks retain the first
snapshot. Undo works after a restart and restores Minecraft, Sodium, feature, tuning and effect switches. Individual
particle selections are preserved by Optimize. Undo keeps its snapshot if restoration fails. A read-only/unwritable
snapshot prevents Optimize from changing settings. No optimization runs during a benchmark or gameplay recording.
Sodium controls reload their values after either button so later Apply cannot overwrite the preset with stale values.
Chunk settings rebuild the renderer; a changed mipmap setting also reloads resources.

Commands: `/fellesopt optimize`, `/fellesopt preset` (preview), `/fellesopt preset apply` (same as Optimize), and
`/fellesopt preset undo`. They work without Sodium; the in-game page requires Sodium.

Validation includes configuration round trips, CPU/heap/RAM/GPU policy boundaries, every tuning value's range, and
dev-client checks for selective particle spawning, master disable/re-enable, directly-created particles, actual
settings page construction, repeated Optimize, every covered value's restoration and refreshed Sodium bindings.
Run the focused checks with `gradlew runSmokeClient -PsettingsSmoke --offline` or
`gradlew runFullStackSmokeClient -PsettingsSmoke --offline`; these also check Optimize/Undo at the main menu.

Validation on 2026-11-17: `build check` passes **78 checks**. Focused settings smoke passes both with Sodium alone
and with FellesVisuals + FakeHax, including pending tuning edits before Optimize, all covered values restored after
repeated clicks, and no failed features. The performance/result/particle screenshots were inspected. The broader
smoke scenarios complete the new checks but fail their separate model/item face-skipping pixel comparison:
153 differing pixels with Sodium alone and 1,400 with the full stack. Those renderer implementations were already
present in the working tree and were not changed for these settings. See `build/settings-smoke.log`,
`build/settings-fullstack-smoke.log` and `build/settings-broad-fullstack-report.txt` for those failures;
`build/settings-final-verification.log` contains the passing final build and focused full-stack run.
Lunar has not been tested or updated with this jar.
