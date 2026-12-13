# What changed over 1,200 combat ticks?

I wanted to know whether skipping unnecessary enchantment work would make a busy server tick more consistently. Allocation was easy to spot in the profile. The harder question was whether players would feel it.

![Allocation and p95 in run order](docs/images/combat.svg)

## Cycle 61 · Active combat

Four JVM launches ran in off, on, on, off order. Each used a flat world, seed 20261208, personality seed 20261213, radius 48, 500 fighting bots with the T3 dia-smp kit, a 4 GiB G1 heap and Java Flight Recorder. After 100 warmup ticks the recorder kept 300 ticks per launch.

| Raw ticks | Allocated GB | Contexts created | Hits | Mean ms | P95 ms |
| --- | ---: | ---: | ---: | ---: | ---: |
| [Off A](docs/data/off-a.csv) | 8.702 | 2,862,344 | 2,885 | 62.459 | 75.325 |
| [On A](docs/data/on-a.csv) | 5.733 | 0 | 2,796 | 59.604 | 82.004 |
| [On B](docs/data/on-b.csv) | 5.822 | 0 | 2,777 | 59.546 | 74.687 |
| [Off B](docs/data/off-b.csv) | 7.763 | 2,862,734 | 2,765 | 61.790 | 76.388 |

The same mod was present in all four runs. Enabling `fast_enchantment_iter` changed both [equipment traversal](src/main/java/dev/felle/optimizations/mixin/server/combat/FastEnchantmentHelperMixin.java) and [tick effects](src/main/java/dev/felle/optimizations/mixin/server/combat/EnchantmentTickMixin.java). The experiment cannot separate their contributions.

**Allocation.** ThreadMXBean measured total allocation on the server thread. Divide the mean of the enabled byte counts by the mean of the controls and subtract that ratio from one. The reduction is 29.82%. This measures allocation over 300 ticks, including unrelated server work. It says little about retained heap.

**Tick time.** Each P95 is the 285th shortest of 300 ticks. Enabling the hooks added 6.679 ms in pair A and saved 1.701 ms in pair B. Every run averaged more than the 50 ms budget for 20 ticks per second. The workload stayed active in every 50-tick interval, though enabled runs averaged 1.36% fewer hits. Several preflight checks exceeded the 20% background CPU limit.

**Decision.** Keep the switch experimental. To make a timing claim I would isolate each hook, repeat the pairs on an idle host and compare launches as the independent observations.

## Check the result

Run `python tools/report.py`. The [script](tools/report.py) checks tick sequence, mean, P95 and cumulative hits against the [exported counters and build hashes](docs/data/combat.json). It regenerates the chart from these files. Each CSV row contains a tick index, elapsed nanoseconds, live bots, targeted bots and cumulative hits. The external combat driver and full JFR files are outside this snapshot.

For a new client experiment, follow the [neutral benchmark protocol](src/neutral/README.md). It controls the camera and crowd and can record a launch with the mod absent. The [gallery](docs/gallery.md) shows the test scenes. Frame rates from this client fixture answer a different question from server tick time.
