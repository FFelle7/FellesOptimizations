# Gameplay recording

Run `/fellesopt record`, play normally for one minute, and read the automatic result in chat.
Movement, turning the camera and changing dimensions are supported. The recorder keeps your feature settings.

Commands:

| Command | Action |
| --- | --- |
| `/fellesopt record` | Record 60 seconds |
| `/fellesopt record 120` | Choose a duration from 5 to 600 seconds |
| `/fellesopt record status` | Show elapsed time |
| `/fellesopt record stop` | Finish early and save a partial result |
| `/fellesopt record cancel` | Discard the current samples |

The existing `/fellesopt bench` still performs a fixed-camera feature on/off comparison. The two modes cannot run
together, so automatic feature switching cannot contaminate a gameplay capture.

## Results

A matching `*-frames.csv` records chronological frame-end offsets, interval durations and paused, menu and unfocused flags. The text report includes an additional foreground-only p95 and p99. All complete intervals remain in the original summary. `/fellesopt trace chunks start` starts the separate local chunk-install and lighting-callback trace.

Chat shows average FPS, 1% and 0.1% lows, frames over 50 ms, the worst frame, client tick timings, and integrated-server
tick timings when available. A text report and matching one-second CSV timeline are written under the game's
`fellesoptimizations/` directory. For Lunar on this machine that is
`C:\Users\felix\AppData\Roaming\.minecraft\fellesoptimizations\record-*.txt` (and the matching `.csv`).

The files include:

- All complete frame intervals: average, median, p95, p99, maximum, and counts over 50/100 ms.
- Client tick work and, in singleplayer, integrated-server tick work: counts, observed ticks per second, mean,
  p95 and maximum milliseconds per tick. Work time excludes waiting for the next scheduled tick.
- Sampled heap use, GC notification count and reported pause time, chunk loads/unloads, and culled render decisions.
- Starting mod/feature settings, VSync and frame cap, camera travel, level changes, and time tagged paused,
  in menus or unfocused. Feature changes during capture are flagged, even if changed back before completion.

On multiplayer servers, server TPS/MSPT is unavailable without server telemetry. The report labels it unavailable;
client tick rates measure the local client. All observed tick rates use the recording's wall time, so pauses reduce
them. GC notification durations can be zero for sub-millisecond pauses on Lunar. Heap peak is sampled about once a
second; recording does not force garbage collection.

FPS lows are the reciprocal of the average of the slowest 1% / 0.1% of intervals (at least one interval). Stalls and
menu frames are retained. A final stalled frame can extend the requested duration and the last CSV bucket. Intervals
which began before the command are excluded. Sampling stops early with an explicit reason if the bounded sample
storage fills. Sorting and file writing happen on a background thread after recording finishes.

For comparisons, repeat the same route with the same graphics settings, frame cap and server conditions. The command
captures the current experience; it does not infer a feature speedup from a changing scene.

## Hook verification and validation

Verified against the local 26.3 sources: `Minecraft.runTick(boolean)` invokes `renderFrame(boolean)` each loop and
`Minecraft.tick()` for scheduled client ticks. The existing frame hook is reused. Fabric lifecycle-events 4.1.9
client tick callbacks bracket `Minecraft.tick()`; server callbacks bracket `MinecraftServer.tickServer(BooleanSupplier)`.
The server callback sites were checked with `javap -v`; `IntegratedServer.tickServer` calls the base method only
on its unpaused path. No additional game mixins, graphics-backend hooks or packet hooks were added.

Unit checks cover percentiles/lows, partial boundaries, a stalled final frame, separate tick work/rates, pause tags,
locale-neutral CSV with unavailable server columns, late callbacks, concurrent server sampling and empty captures.
Both smoke scenarios exercise the real command, a full one-minute moving capture, cancellation, mutual exclusion
with `/bench`, partial saving and the generated text/CSV files. Lunar validation remains pending.

Verified on 2026-11-15: offline `build check` passed all 56 checks. Both smoke tasks passed with zero features
disabled by failure, and all eight screenshots were inspected. The one-minute moving captures retained 67,984
frames in the standalone client and 17,128 frames with FellesVisuals/FakeHax; both retained 1,200 client ticks,
1,200 integrated-server ticks and 180 blocks of real-camera travel. Example full-stack report:
`run/fellesoptimizations/record-20261115-140624-781-4262835778159728679.txt` (matching `.csv`).
