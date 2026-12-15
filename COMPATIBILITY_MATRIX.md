# Current compatibility · 13 December 2026

[Beta 2 private ZIP](private-beta/FellesOptimizations-0.1.0-beta.2-private.zip) · [Guide](private-beta/0.1.0-beta.2/README.md) · [Release evidence](private-beta/0.1.0-beta.2/evidence.json) · [Cycle 51+ results](implementation/cycle51/RESULTS.md) · [Ledger](COMPLETION_MATRIX.md)

| Build | Verified combination | Boundary |
|---|---|---|
| Private BD7FCA44 | Java 25, Minecraft 26.3, Loader 0.20.1, Fabric API 0.165.0+26.3. Eight dedicated launches and six stock OpenGL graphical pairings. Vanilla peer, restart, safe mode, re-enable and removal. | Additional mod IDs suppress the four hooks. No client FPS, integrated-server, pack or Lunar performance qualification. |
| Full B4515B79 | Installed-config clone with Fabric API 0.166.2+26.3, F-Bots A8876262 and three worldgen JARs. Separate instrumented client migration runs with Sodium 0.9.2, missing Sodium and Iris 1.11.7 with shaders off. | Production storage untouched. The copied dependency subset excludes ancillary services. |
| Full B4515B79 and FellesVisuals 0.13.0 90C68028 | Official Lunar 26.3, 500-bot local dedicated FFA with guarded F-Bots 18EFBAD5. SHA and source checked. | The ordinary server keeps A8876262. CA9012CB is an independent Visuals build. No cross-build parity inferred. |
| Staged 8CFD98C0 | Java 25, Loader 0.20.1, API 0.165.0. Same 20F6DF73 overlay verified the nested serialization fix and nine FULL reopens. | Uninstalled. No Lunar, profile migration, throughput or extended retirement credit. |
| Staged 4FE29DD6 | Two processors, 1 GiB, same Loader and API as 8CFD98C0. Three passes including light and section retirement. | Full profile, mixed recipients, performance and graphics unqualified. |
| Ordinary Lunar with B4515B79 and independently installed Visuals 4915AFA3 | Loaded hashes and profile paths verified after the newer restart. | No performance data on this Visuals binary. |
| Development compiler | Additional Riftlands and Highlands controls, previous and compiled implementations on seed 761991. Identical controlled stage, structure, terrain and serialized lighting checks plus repeated restarts. | The earlier relief:highlands case was a distinct preset. Changing a function on reload does not replace worldgen registries. |

## Earlier coverage

# 0.1.0-beta.1 private coverage

[Private package](private-beta/FellesOptimizations-0.1.0-beta.1-private.zip) · [Guide](private-beta/0.1.0-beta.1/README.md) · [Checksums](private-beta/0.1.0-beta.1/SHA256SUMS) · [Campaign evidence](implementation/cycle43/RESULTS.md)

| Combination | Result |
|---|---|
| Vanilla Minecraft 26.3 client → Fabric server with private JAR | Passed stock graphical route, Overworld → Nether → Overworld, 1,241 server bulk writes |
| Both endpoints with the private JAR | Passed same route, 1,244 server bulk writes |
| Default private client → vanilla server | Passed after removal, no optimization on the client |
| Extra separately installed module on server | Passed suppression with no applied mixin and no writes |
| Other game versions, mod stacks, shader combinations, integrated singleplayer or authenticated Lunar | No private qualification |

Tests used Java 25.0.5+8, Fabric Loader 0.20.1 and Fabric API 0.165.0+26.3. Client graphics were OpenGL on an RTX 5070. This coverage excludes the full development configuration.

## Historical and development coverage

# Minecraft 26.3 compatibility · 13 December 2026

**Internal tests only.** Narrowest proposed support is stock 26.3, Java 25, Loader 0.20.1 and Fabric API 0.165.0+26.3. Optional integrations require their own positive and negative checks. An unlisted combination is unverified. Keep optional shortcuts off when another mod owns the operation. [Tested SHA](CAMPAIGN_CHECKPOINT.md) · [endpoint records](implementation/completion/recovery/joins.json) · [client records](implementation/completion/recovery/clients.json).

**Cycle 35 delta.** B8523AA6 passed standalone production-loader server startup, loopback chunk receipt, shutdown and offline FULL reopen with Fabric API 0.165.0. The independent packaged parity suite used an extra test overlay. Riftlands 1.0.0, Highlands 2.0.0 and Relief 4.3.1 with the overlay matched 81 target positions through fill, surface, carving and saved terrain. The 2500 and 5000 trials used FO 99AC5CA1, a seeded PvP lab JAR and API 0.166.2. The live Lunar sample used C743464C. These are separate compatibility observations. No fresh shader-pack, Vulkan or packaged graphical claim follows.

**Cycles 36–38.** [B8523AA6 client tests](implementation/cycle33/parity-b852/clients.json) cover integrated startup with and without Sodium, selected migration paths, restart, and safe mode. The [four multiplayer routes](implementation/cycle33/parity-b852/joins.json) cover FO on either endpoint alone and both endpoints together. The server-only client still uses a Fabric driver. The [vanilla removal trial](implementation/cycle33/parity-b852/vanilla-rollback-5f72396y.json) verified the saved player stack, barrel stack and tagged entity after removing all mods. A hidden Sodium client observed active guarded F-Bots in three local tests. No production Lunar or shader-pack validation follows.

**Cycles 39–40.** The current universal JAR completed [eight model reloads](implementation/cycle33/parity-b852/reload-4n4llllo.json) and [twelve model and item reloads](implementation/cycle33/parity-b852/reload-1gyc6mi9.json) with Sodium 0.9.2, RTX 5070 and the OpenGL backend. These experimental paths are disabled by default. This is a main-lane lifetime check. No active shader packs or external cosmetics were validated.

**Cycle 41.** The [contrasting preset sequence](implementation/cycle33/parity-b852/contrast-rollback.json) exercised all 22 video and 12 Sodium options on B8523AA6. The same disposable profile survived absence of Sodium, a safe-mode launch, restoration and a final restart. The tested adapter uses some Sodium client classes outside its public API. Compatibility with other builds remains unverified.

**Cycle 42.** [C943266C](implementation/cycle33/parity-c943/source-manifest.json) recorded 35 eligible sections at a 750 ms fade during a [no-Sodium round trip](implementation/cycle33/parity-c943/join-trace.json). Sodium 0.9.2 reported section readiness during two new paired fights. C943266C also passed the [five-launch contrasting preset test](implementation/cycle33/parity-c943/contrast-rollback.json), with all 73 recorded settings restored. See [the server test record](implementation/cycle33/RESULTS.md#cycle-42--packaged-verification) before using any lighting evidence.

## Earlier Cycle 32 evidence

| Installation or combination | Evidence on that build | Limits |
|---|---|---|
| Fabric client, no Sodium, FV, Carpet-F or C2ME | Packaged startup, integrated world, 32 mannequins, shutdown and save | Short neutral run |
| FO client only against vanilla server | Passed real loopback join and Nether round trip to vanilla Main | Offline test profile |
| FO dedicated only against Fabric client without FO | Same route passed, plus independent protocol receipt probe | Client includes neutral instrumentation. Stock uninstrumented graphical client still open |
| FO both ends | Same route passed with both runtime hashes checked | No authenticated online or WAN test |
| Dedicated, no optional siblings | Packaged GameTest parity and ordinary server save and reopen | See [scope](BENCHMARKS.md) |
| Removal on a copied save | [Vanilla 26.3 rollback](implementation/completion/recovery/vanilla-rollback.json) served a chunk and flushed. Independent reader found all nine expected FULL positions | Presence and status only. No general content-equivalence claim |
| Sodium 0.9.2 | Startup, migration of legacy options, save and shutdown | No shader or rendering equivalence claim |
| Sodium preset on fresh test profile | Low applied to 40 settings. Distances 12 and 10 changed to 6 and 5, restored on undo and restart. Legacy features and smoke filter returned after migration undo | Selected fields only. Other profiles and arbitrary overrides open |
| Sodium 0.9.2 with startup failure marker | Only diagnostics enabled. Original config preserved and marker cleared after success | Forced recovery by marker in a copy |
| Sodium 0.9.2 with Iris 1.11.7 | Started, world loaded, shaders explicitly disabled, clean shutdown | No active shader-pack test. Iris alone unverified |
| Guarded F-Bots lab build, Fabric API 0.166.2 | [FO at defaults](implementation/completion/carpet/combined-runs.json) loaded with experimental F-Bots in three fresh dedicated servers | FIGHT negative control and two active FFA screens. No production sibling claim |
| Lunar, FellesVisuals, FakeHax, installed F-Bots, PvP, Felles-Worldgen, Riftlands, Highlands | Older installed artifacts or isolated projects only | No current combined run |
| VMP, ServerCore, Starlight or ScalableLux | Source-level overlap review for sender, scheduling, autosave and lighting | Individual coexistence runs pending |
| C2ME, Lithium, FerriteCore, Krypton | Review generation, simulation, storage and network gates separately | No runtime sign-off |
| EntityCulling, MoreCulling, ImmediatelyFast, Enhanced Block Entities, Dynamic FPS | Gate and fallback tests incomplete | Check each ambiguous renderer and resource lifecycle |
| Dynamic lights, custom resource packs and active shaders | Open | Require pass and model eligibility, reloads and captures |
| Hardware | NVIDIA RTX 5070 isolated OpenGL sky measurements | No general vendor guarantee. AMD and Intel open. Vulkan campaign omitted by design |

Reproduce the three joins with `python tools/multiplayer-smoke.py client server both` in the local development setup with accepted disposable EULA, cached dependencies and the built JAR. Each run creates a fresh whitelisted loopback server and a neutral Fabric test client without Sodium. The client checks package origin or absence, then waits for a connected player with a loaded chunk and no GUI for 40 consecutive ticks at each stop. The server moves the spectator from Overworld to Nether and back, verifies departure and flushes before shutdown. This does not cover combat, visible rendering, protocol extensions, long sessions or cross-version compatibility. Sandbox auth discovery, missing test post effect and command ambiguity warnings remain in development logs.
