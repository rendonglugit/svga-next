# English demo / live verification guide

The sample APK is built from the **same checkout** as the four library modules. Main is currently `0.1.5-SNAPSHOT` (P1/P2 + Demo); Maven Central `0.1.4` is the immutable P0 release. Do not confuse the two.

## Start in English

Build with JDK 17 and Android SDK 35:

```sh
./gradlew :sample:assembleDebug :sample:assembleBenchmark
adb -s TEST_DEVICE install -r sample/build/outputs/apk/debug/sample-debug.apk
```

English is selected on English system locales (or use the workbench's persistent English/中文 switch). The launcher shows the checkout version, and the feature labs preserve their locale across navigation. The debug APK is suitable for exploring features and observing functional counters. For performance comparisons install the shell-profileable, non-debuggable `sample-benchmark.apk` instead; use a dedicated test device.

## Evidence, not marketing scores

| Demo | What it verifies | Interpretation |
|---|---|---|
| Next Runtime Lab | Real same-key request/cache/coalescing, speculative preparation, host viewport ownership, ready and first CPU draw observations | Local measured results from the current runtime; cache misses/rejections are visible, not treated as zero. Not a GPU/frame-presentation benchmark. |
| Dynamic content | Independent avatars/text/badges, layer visibility, inverse-transformed hit areas, separate view instances | Business asset compatibility and visual inspection; not pixel-perfect masking claims. |
| Legacy compatibility | Existing `com.opensource.svgaplayer` API and shared resource ownership | Demonstrates migration with project substitution, not a universal guarantee for every upstream asset. |
| Three-engine benchmark | SVGA-Next, pinned official, official + entity cache; warm decode vs repeat load and P95/P99 CPU drawing observations | Equal workload for the selected scenario. Cache hit performance is distinct from parse performance. |
| List stress | Three engines on the same local materials, ORIGINAL decoding, matching viewports and a fixed 30s scroll | Observe lifecycle, resource estimates, actual success/failure and trace separately. |
| Dedicated profiler labs | Normal, fullscreen and downsample comparisons | Device-dependent; use explicit size and equal assets, compare quality before lowering resolution. |

The renderer keeps the Canvas backend. P1 scratch reuse, exact dash caching and matte grouping are covered by targeted JVM/Robolectric regressions, including native bitmap pixel assertions; the Demo is not proof of an across-device GPU speedup.

### Confirm the sample resolves local modules

```sh
./gradlew :sample:dependencyInsight --configuration debugRuntimeClasspath --dependency svga-runtime
./gradlew :sample:dependencyInsight --configuration debugRuntimeClasspath --dependency SVGAPlayer-Android
./gradlew :sample:dependencyInsight --configuration debugRuntimeClasspath --dependency benchmark-upstream
```

Verified using the Gradle `debugRuntimeClasspath` dependency report: the first resolves `project :svga-runtime`, with local `svga-core` and `svga-player`. The old coordinate maps to `project :svga-compat`. The official comparator is the separately namespaced `project :benchmark-upstream` pinned to upstream commit `662d0dc`, not a dependency of the published runtime.

For automated capture and caveats, see [P1/P2](P1-P2.md) and [PERFORMANCE](PERFORMANCE.md). The historical Pixel 8 0.1.3 raw data is exactly that — historical, not new measurements.
