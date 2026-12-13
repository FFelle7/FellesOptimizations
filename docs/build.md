# Checking the development snapshot

The reference build used Java 25 with a populated Gradle cache on Windows. The SHA-256 of the local Sodium compile dependency was `87a5bb39f7e6e41106e77f122f82fc93f9d3bc0b6ebcb746b314172a446a287a`. Check it with `Get-FileHash libs/*.jar`. The repository includes the Gradle wrapper. It excludes game and renderer binaries.

```powershell
.\gradlew.bat --offline build check serverTestClasses neutralClasses smokeClasses
python tools/check-artifact.py
python tools/report.py
```

Omit `--offline` on a fresh machine. The two Python scripts use the standard library and were tested with Python 3.12.

The [13 executable suites](tests.txt) ran 158 checks with zero failures. Use `check` to run them. The standard JUnit task is disabled. Some tests inject exceptions to check recovery, so look for the suite totals and final Gradle status.

The [archive check](artifact.json) inspected 438 entries and six mixin configurations. It checks the mod metadata and looks for development fixtures that would leak into the game. The recorded checksum identifies this local build. The [combat runs](../BENCHMARKS.md) used an earlier build.

Compiling the smoke, neutral and server test fixtures checks their dependencies. Running the game is a separate step. The graphical captures here came from earlier OpenGL sessions. Vulkan remains untested.

## Source sets

- [main](../src/main) holds common startup, configuration and logical server work.
- [client](../src/client) holds render hooks, client diagnostics and optional integrations.
- [test](../src/test) contains the regression harness. [serverTest](../src/serverTest) holds in-game parity checks.
- [neutral](../src/neutral), [smoke](../src/smoke) and [autobench](../src/autobench) contain development drivers.
- [lab](../lab) preserves standalone experiments outside the Gradle build.
