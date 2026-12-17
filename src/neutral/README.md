# Neutral crowd benchmark

This development-only Fabric client fixture runs in a disposable subdirectory of `build`. It does not depend on FellesOptimizations or measure through its diagnostics. The absent arm verifies that Fabric loaded no FellesOptimizations mod. A packaged arm verifies the actual Fabric origin and records the selected JAR's SHA-256. Sodium 0.9.2 is present in all arms by default. Use `-PneutralNoSodium` for the neutral Fabric fixture on the stock renderer.

Use separate, equivalently initialized run directories for each treatment. Freeze a copy of each JAR under a different name before the first run. Seed the same explicit Felles feature settings in both packaged arms for an implementation-only comparison. Fresh default configurations instead compare the experience each build ships, including differences in feature defaults.

```powershell
.\gradlew.bat --offline runNeutralClientBench -PneutralRunDir=build/bench-absent -PneutralCount=192
.\gradlew.bat --offline runNeutralClientBench -PneutralRunDir=build/bench-previous -PneutralCount=192 '-PneutralJar=build/neutral-input/previous.jar'
.\gradlew.bat --offline runNeutralClientBench -PneutralRunDir=build/bench-current -PneutralCount=192 '-PneutralJar=build/neutral-input/current.jar'
```

The fixed seed, layout, equipment, camera, time and weather are common. The fixture takes one empty window and three crowd windows by default. Choose 0, 32, 128, 192 or 250 mannequins. Use `-PneutralSeconds=2 -PneutralWindows=1 -PneutralWarmupTicks=100` for a short plumbing check. Fresh runs use 1280×720, 12-chunk render and simulation distance, VSync off and the game's uncapped frame-limit setting. Supply identical client options, shaders and sibling mods across arms when doing a controlled compatibility comparison. The first-launch accessibility prompt is skipped only in the isolated benchmark directory.

Each `neutral-result-*` directory contains `metadata.txt`, raw `frames.csv` and per-window `summary.csv`. The client also saves a crowd screenshot outside the measured windows. The raw flags are bit 0 for unfocused, bit 1 for menu/overlay/paused, and bit 2 for camera drift. An interval is tagged if either endpoint has the flag. Keep the device and focus stable. Treat a short smoke launch or a focus-contaminated run as a diagnostic only. Use separate counterbalanced launches as statistical units.

## Stock terrain upload observation

Run `python tools/multiplayer-smoke.py both --terrain --trace` on an isolated graphical host. The disposable fixture visits two high-contrast panels and returns to the first. Its capture includes a 180° reversal. Use `--sodium` for the separate compatibility case. The latter must report no stock mesh events. The observer never modifies the Sodium mesh classes.

The trace joins each stock compile result to its own mesh serial. The batch clock can overlap the end of compiler work. A fence poll follows the callback and can be later than the visible sample. The fence covers previous commands and polling delay. Its elapsed time cannot be attributed entirely to terrain uploads. Canceled compilations can lack callbacks. The verifier rejects mismatched serials, duplicate callbacks, invalid clock sequences, overflow, unretired observations and any trip without a solid vertex submission before or at the first positive sample. Multiple meshes can belong to a trip. A submission does not identify which one contributed the final pixels.

`visible_samples` gives the last negative and first positive sampled frames relative to camera arrival. A null last miss means that the very first frame sampled passed. These measurements describe the render target, with no monitor scanout evidence. `python -B tools/test_terrain_witness.py` tests the verifier without launching a game.
