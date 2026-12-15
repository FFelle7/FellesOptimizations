# Private performance test · Minecraft 26.3

[Beta 2 private ZIP](private-beta/FellesOptimizations-0.1.0-beta.2-private.zip) · [Guide](private-beta/0.1.0-beta.2/README.md) · [Release evidence](private-beta/0.1.0-beta.2/evidence.json) · [Cycle 51+ results](implementation/cycle51/RESULTS.md) · [Ledger](COMPLETION_MATRIX.md)

For invited testers, 0.1.0-beta.2 combines four opt-in server optimizations in one universal JAR. Use a separate instance. The development build has a wider feature set and separate settings. Keep the two installations separate. No public release.

## Development reference

# FellesOptimizations for Minecraft 26.3

**[0.1.0-beta.1 private test package](private-beta/0.1.0-beta.1/README.md) is available locally.** Only the narrow opt-in palette writer is included. The full development build described below and public distribution remain on hold. The same Fabric JAR runs on a client or dedicated server. Fabric Loader and Fabric API are required. No optional sibling mod, renderer or automation driver is required for basic use.

[Installation, settings, recovery and bug reports](BETA_READINESS.md) · [Tested combinations](COMPATIBILITY_MATRIX.md) · [Open release gates](RELEASE_BLOCKERS.md) · [Version and SHA-256 record](CAMPAIGN_CHECKPOINT.md)

Use a fresh profile and a disposable copy of any world. The conservative defaults start internal services only. Server scheduling, packet reuse, accelerated terrain generation, GPU instancing and changes to visual or simulation fidelity require separate validation. Existing configurations may retain opt-ins. [Client options and undo](docs/settings-and-optimize.md) explains the settings controls.

## Build and verification

The reference build uses JDK 25, Minecraft 26.3, Loader 0.20.1 and Fabric API 0.165.0+26.3. The development setup includes `libs/sodium-fabric-0.9.2+mc26.3.jar` for compilation. The mod does not bundle Sodium. The commands below assume a populated offline Gradle cache and Python 3.12.

```powershell
.\gradlew.bat --offline build check serverTestClasses neutralClasses
python tools/check-artifact.py
python tools/check-completion-evidence.py
python tools/dedicated-smoke.py --gametest --parity-profile
```

The archive check inspects the current JAR. The evidence checker verifies prior results. A newly built binary needs its own runtime checks. Only the universal binary in `build/libs` is intended for local installation. Exclude source archives, development drivers and the experimental parity configuration. No build task deploys the test artifact to the live profile.

## Engineering record

[Candidate matrix](COMPLETION_MATRIX.md) · [JSON](implementation/completion/matrix.json) · [What changed](PROGRESS.md) · [Measurements](BENCHMARKS.md) · [Reconciliation](ROADMAP_RECONCILIATION.md) · [Raw evidence and isolated patches](implementation/completion/README.md)

The [license](LICENSE), [GPL text](COPYING) and [third-party record](THIRD_PARTY.md) apply to this project. The experimental work on other projects stays in separate local copies.
