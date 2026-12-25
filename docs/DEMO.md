# English demo / live verification guide

The sample APK is built from the **same checkout** as the four library modules. Maven Central `0.1.5` is published from source `7a4a350`. The [versioned sample build](https://github.com/rendonglugit/svga-next/actions/runs/51724124302/artifacts/17825273876) is available as a CI artifact (sign-in required). GitHub Release attachment publication is pending tag-creation authorization.

## Start in English

Build with JDK 17 and Android SDK 35:

```sh
./gradlew :sample:assembleDebug :sample:assembleBenchmark
adb -s TEST_DEVICE install -r sample/build/outputs/apk/debug/sample-debug.apk
```

English is selected on English system locales (or use the workbench's persistent English/中文 switch). The launcher shows the checkout version, and the feature labs preserve their locale across navigation. The debug APK is suitable for exploring features and observing functional counters. For performance comparisons install the shell-profileable, non-debuggable `sample-benchmark.apk` instead; use a dedicated test device.

## Evidence, not marketing scores

<!-- SYNC:DEMOS:BEGIN -->
| Demo (main) | What it exercises |
|---|---|
| Workbench ([`MainActivity`](https://github.com/rendonglugit/svga-next/blob/main/sample/src/main/java/dev/svganext/sample/MainActivity.kt)) | Source version indicator, persistent language switch, feature-first navigation. |
| Next Runtime Lab ([`RuntimeLabActivity`](https://github.com/rendonglugit/svga-next/blob/main/sample/src/main/java/dev/svganext/sample/RuntimeLabActivity.kt)) | Actual cold/warm 2/6 same-key requests, sequential prefetch hit and queued foreground promotion, sampling estimates, viewport rebind and first CPU draw. Not GPU presentation. |
| Dynamic content ([`DynamicDemoActivity`](https://github.com/rendonglugit/svga-next/blob/main/sample/src/main/java/dev/svganext/sample/DynamicDemoActivity.kt)) | Avatar, nickname, badge, layer visibility, rectangular hit regions and independent two-view dynamic instances. |
| Legacy compatibility ([`CompatDemoActivity`](https://github.com/rendonglugit/svga-next/blob/main/sample/src/main/java/dev/svganext/sample/CompatDemoActivity.kt)) | Legacy APIs and Safe-Clear scenarios using the local compat module. |
| Three-engine benchmark ([`PerformanceActivity`](https://github.com/rendonglugit/svga-next/blob/main/sample/src/main/java/dev/svganext/sample/PerformanceActivity.kt)) | Next / official / official + cache. All repeat-load arms use ORIGINAL; separate scenario-sampled kernel. JSON exports policy, estimated bytes and observed cache hits; CPU P95/P99, not GPU performance. |
| 30-second list stress ([`ListPerformanceActivity`](https://github.com/rendonglugit/svga-next/blob/main/sample/src/main/java/dev/svganext/sample/ListPerformanceActivity.kt)) | Three engines, local mixed assets, ORIGINAL resolution, equal viewports. Official arms use a host cap of 2 active / 32 queued decodes; collect FrameTimeline separately. |
| Single-view profiler ([`NormalPerformanceActivity`](https://github.com/rendonglugit/svga-next/blob/main/sample/src/main/java/dev/svganext/sample/NormalPerformanceActivity.kt)) | Manual normal-size playback and onDraw observation; inspect with Android Studio or Perfetto. |
| Fullscreen profiler ([`FullscreenPerformanceActivity`](https://github.com/rendonglugit/svga-next/blob/main/sample/src/main/java/dev/svganext/sample/FullscreenPerformanceActivity.kt)) | Fullscreen playback on the actual content area; local fixture default. |
| Small-widget profiler ([`DownsamplePerformanceActivity`](https://github.com/rendonglugit/svga-next/blob/main/sample/src/main/java/dev/svganext/sample/DownsamplePerformanceActivity.kt)) | Manual bitmap sampling comparison in a 64dp widget; inspect image quality and size separately. |
<!-- SYNC:DEMOS:END -->

The renderer keeps the Canvas backend. P1 scratch reuse, exact dash caching and matte grouping are covered by targeted JVM/Robolectric regressions, including native bitmap pixel assertions; the Demo is not proof of an across-device GPU speedup.

### Confirm the sample resolves local modules

```sh
./gradlew :sample:dependencyInsight --configuration debugRuntimeClasspath --dependency svga-runtime
./gradlew :sample:dependencyInsight --configuration debugRuntimeClasspath --dependency SVGAPlayer-Android
./gradlew :sample:dependencyInsight --configuration debugRuntimeClasspath --dependency benchmark-upstream
```

Verified using the Gradle `debugRuntimeClasspath` dependency report: the first resolves `project :svga-runtime`, with local `svga-core` and `svga-player`. The old coordinate maps to `project :svga-compat`. The official comparator is the separately namespaced `project :benchmark-upstream` pinned to upstream commit `662d0dc`, not a dependency of the published runtime.

For automated capture and caveats, see [P1/P2](P1-P2.md) and [PERFORMANCE](PERFORMANCE.md). The historical Pixel 8 0.1.3 raw data is exactly that — historical, not new measurements.

The formal publication gate is documented in [RELEASE-STABILITY](RELEASE-STABILITY.md). Passing this Demo smoke does not replace physical-device acceptance.
