# FellesOptimizations

A Fabric mod for Minecraft 26.3. I started with a rendering problem. When a wall hides a room full of entities, how much work can the client skip, and how quickly can it recover when someone breaks the wall?

That question led to a visibility worker, a repeatable crowd scene and eventually a separate set of server experiments. The client and server ship in one JAR. The profiling tools stay in development source sets.

[Development notes](docs/progression.md) · [Benchmark data](BENCHMARKS.md) · [Screenshots](docs/gallery.md) · [Build and test](#build-and-test)

![128 armored mannequins in the neutral benchmark world](docs/images/crowd.png)

*The client benchmark with 128 mannequins. The camera, equipment and world stay fixed across launches. The server experiment below uses a different workload.*

## The result that kept a switch off

In a 500-bot combat test, the server kept creating millions of temporary enchantment contexts. With two experimental hooks enabled, the server thread allocated **29.82% fewer bytes** on average. I was interested in the long ticks. Those got worse in the first pair and better in the second.

![Four runs comparing total allocation and 95th percentile tick duration](docs/images/combat.svg)

With just two pairs and background CPU activity, I kept this experimental. The [four recordings and calculation](BENCHMARKS.md) show exactly what changed. You can check the numbers with `python tools/report.py` without launching Minecraft.

## Where to start in the code

| Question | Implementation | Check |
| --- | --- | --- |
| Can a late worker result hide an entity in a new world? | [VisibilityService](src/client/java/dev/felle/optimizations/visibility/VisibilityService.java) | [World replacement and stalled worker tests](src/test/java/dev/felle/optimizations/visibility/VisibilityTransitionTests.java) |
| What if a feature breaks during startup? | [CrashGuard](src/main/java/dev/felle/optimizations/core/CrashGuard.java) | [Recovery tests](src/test/java/dev/felle/optimizations/core/RecoveryTests.java) |
| What survives a process exit halfway through a save? | [Experimental buffered writer](lab/storage/PlayerSaveBatch.java) | [Five interruption points](docs/progression.md#interrupting-a-save) |

## Build and test

This is a development snapshot. Use a disposable instance and a copy of your world. The private test binaries and local profiles are excluded.

1. Install JDK 25. The Gradle wrapper resolves Minecraft 26.3, Fabric Loader 0.20.1 and Fabric API 0.165.0+26.3.
2. Place the [Sodium](https://modrinth.com/mod/sodium/versions) development dependency at `libs/sodium-fabric-0.9.2+mc26.3.jar`. The client options adapter needs this exact API at compile time. Sodium is optional when running the finished mod. The [build notes](docs/build.md) include the checksum.
3. Run these commands from the repository root. On macOS or Linux use `./gradlew` in place of `.\gradlew.bat`.

```powershell
.\gradlew.bat build check serverTestClasses neutralClasses smokeClasses
python tools/check-artifact.py
```

The output is `build/libs/FellesOptimizations-0.1.0.jar`. Install it alongside Fabric Loader and Fabric API. The [neutral benchmark](src/neutral/README.md) can also run with the mod completely absent.

## About this repository

I developed FellesOptimizations with AI assistance, including implementation, testing and documentation. This repository collects the source and selected measurements from my local development history. The [project notes](docs/progression.md) cover the decisions behind the code and the questions still open.

[LGPL-3.0-only](LICENSE) · [GPL text](COPYING) · [Third-party credits](THIRD_PARTY.md)
