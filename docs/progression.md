# Development notes

## From a blocked doorway to a worker thread

The earliest local commits went from a boot message to a feature registry, then entity and block-entity occlusion. The interesting case was a wall disappearing while the worker still had a perfectly good answer for the previous frame.

| Wall in place | After the wall opens |
| --- | --- |
| ![Closed test wall](images/on.png) | ![Chest rows visible beyond the opening](images/wall-open.png) |

The [visibility service](../src/client/java/dev/felle/optimizations/visibility/VisibilityService.java) gives the worker its own occlusion volume. The client queues changes and checks the revision and camera position before trusting a result. A move of more than one block invalidates the answer. [Hysteresis](../src/client/java/dev/felle/optimizations/visibility/Hysteresis.java) requires two consecutive hidden observations. One visible observation clears the streak. After 150 ms without fresh evidence, the object is visible again.

Moving the queue to the worker creates a subtle memory problem. The queue can look empty while the worker still holds every snapshot. The service charges that detached batch against the limits of 4,096 operations and 16 MiB. The [transition tests](../src/test/java/dev/felle/optimizations/visibility/VisibilityTransitionTests.java) deliberately stall the worker and reuse IDs after a world change.

## Making a scene repeatable

Gameplay recordings came next. A recording captures a hitch, but repeating the same camera movement and player activity by hand is difficult. The first crowd profiler grew into a [separate client fixture](../src/neutral) with fixed equipment and camera position. It can measure a baseline without loading the mod. The [gallery](gallery.md) includes a pixel comparison that still needs investigation.

## Following allocation onto the server

A static crowd exercises rendering. Combat also runs equipment and enchantment logic every tick. In [cycle 61](../BENCHMARKS.md), context creation dropped to zero in the instrumented path. The conflicting tail times were enough reason to keep measuring.

## Interrupting a save

In cycles 66 and 67 the question shifted to storage. A gzip header could reach a synchronous file in a separate ten-byte write. The [prototype](../lab/storage/PlayerSaveBatch.java) stages up to 8 KiB and keeps synchronous output. An early fault test exposed a second problem. Cleanup masked the original error on write 11 of 13. The writer now retains the first failure.

[Replaying](../lab/storage/SaveReplay.java) 500 bot saves and 15 backups produced 953,267 identical compressed bytes and equal decoded tags. File sink calls fell from 1,030 to 515. The [replay summary](data/storage.json) also records 13 synthetic sizes, seven overflow cases, 42 injected failures and four synchronous replacements.

The [interruption fixture](../lab/storage/InterruptSave.java) started with revision 2 committed and attempted to save revision 3. Five child JVMs halted at different points. A fresh reader then [loaded each save](data/reopen.json).

| Stop point | Revision loaded |
| --- | ---: |
| Empty temporary file | 2 |
| Partial compressed payload | 2 |
| Complete temporary file, closed | 2 |
| Backup only, simulated intermediate state | 2 |
| Replacement finished | 3 |

The temporary file never won over a committed save. These were process exits on a live filesystem. Power loss and live server latency remain open questions. The lab files are outside the mod and depend on a separate Minecraft classpath and disposable fixtures. The original player records are excluded.
