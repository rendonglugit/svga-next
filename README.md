# SVGA-Next

<p align="center">
  <strong>SVGA playback, resource ownership and legacy migration for Android</strong>
</p>

<p align="center">
  <a href="README.md">English</a> | <a href="README.zh-CN.md">简体中文</a> | <a href="https://rendonglugit.github.io/svga-next/">GitHub Pages</a>
</p>

<!-- SYNC:STATUS:BEGIN -->
[![Maven Central 0.1.4](https://img.shields.io/badge/Maven%20Central-0.1.4-blue.svg)](https://central.sonatype.com/artifact/io.github.rendonglugit/svga-compat/0.1.4) ![main 0.1.5](https://img.shields.io/badge/main-0.1.5-teal.svg) ![Apache 2.0](https://img.shields.io/badge/license-Apache--2.0-green.svg) ![Android API 21+](https://img.shields.io/badge/Android-API%2021%2B-green.svg) ![Kotlin 2.1.0](https://img.shields.io/badge/Kotlin-2.1.0-purple.svg)

| Status | Version and scope |
|---|---|
| Maven Central | `0.1.4`, published P0 and existing capabilities; [release workflow](https://github.com/rendonglugit/svga-next/actions/runs/51612214048) |
| Main / Demo | `0.1.5`, P1/P2, stability fixes and bilingual sample; release candidate, not published on Central |
| Validated source baseline | `db22a12`: 220 passing tests / 177 audited source files; [Android CI / APK](https://github.com/rendonglugit/svga-next/actions/runs/51711509020) |
| Real-device evidence | Pixel 8/API 37 and Redmi 9C/API 29: 10/10 each; vivo/API 35: six targeted tests. Snapshot evidence, not final APK; see the 0.1.5-only maintainer exception. [Evidence](docs/STABILITY-2026-12-25.md) |
<!-- SYNC:STATUS:END -->

**Release policy:** candidate source is not a release until the [stability gate](docs/RELEASE-STABILITY.md) passes; emulator smoke and JVM tests do not certify physical GPU/audio behavior.

---

> Release 0.1.4 includes P0 reliability hardening and optional SMALL/MEDIUM decode tiers. Available on [Maven Central](https://central.sonatype.com/artifact/io.github.rendonglugit/svga-compat/0.1.4). The historical 0.1.3 benchmark results are unchanged. See [P0 validation and limits](docs/P0-RELIABILITY.md).
> **Main (0.1.5 candidate, not published) is ahead of Maven 0.1.4:** P1 renderer scratch reuse, P2 opt-in foreground/speculative scheduling and local diagnostics, and the redesigned sample workbench are [unreleased source changes](docs/P1-P2.md). New pre-release device evidence is linked below; the final versioned APK is not physically retested under the [0.1.5-only exception](docs/release-evidence/2026-12-25/0.1.5-maintainer-review.md).

**SVGA-Next** is an independently maintained, modern Android SVGA playback and resource management library. Its rendering engine is refactored from the Apache-2.0 official `SVGAPlayer-Android` (`662d0dc`), while the resource management layer is built from scratch with explicit reference-counted ownership (`ResourceLease`), byte-sized LRU caching (`ByteSizedCache`), in-flight request coalescing, and lifecycle-aware view binding (`ManagedSvgaImageView`).

It uses an independent `dev.svganext.*` namespace so it can run side-by-side with legacy `com.opensource.svgaplayer`, or use `svga-compat` for import/XML-preserving migration. Validate business assets, callback/audio behavior and decode limits before production rollout; API compatibility is not a guarantee that every asset or behavior is identical.

## Why SVGA-Next?

Built for repeated, concurrent SVGA assets in chat rooms, live gifts and RecyclerView. Coalesce duplicate preparation, retain decoded resources while any view owns a lease, enforce byte budgets and cancel recycled rows. The goal is predictable resource ownership rather than a claim that every frame renders faster.

- **Try it:** [Maven quick start](#quick-start) (published 0.1.4) · [Demo and verification guide](docs/DEMO.md) · [Latest tested source build](https://github.com/rendonglugit/svga-next/actions/runs/51711509020) (CI artifact, sign-in required).
- **Evidence:** [Three-device pre-release acceptance](docs/STABILITY-2026-12-25.md) · [Pixel 8 raw benchmark](docs/release-evidence/2026-12-25/pixel8-api37-benchmark.json).

### Recent pre-release measurements (db22a12, 0.1.5-SNAPSHOT)

Same source on three physical devices; these numbers are not yet measurements of the final versioned candidate. Pixel 8 and Redmi 9C each passed all ten instrumented tests; vivo passed six targeted cases. 30-second Next list stress: 1,187 / 1,238 / 1,187 successful loads (Pixel 8 / vivo / Redmi), zero reported failures; bind-to-first-CPU-draw P95 19.56 / 19.57 / 56.71 ms. These are not presented FPS or equal-scheduler throughput comparisons.

| Pixel 8, heartbeat.svga | Next | Official | Official + cache |
|---|---:|---:|---:|
| Warmed decode median | 583.44 ms | 657.53 ms | 702.76 ms |
| Repeat load median (ORIGINAL) | 0.068 ms | 680.93 ms | 0.028 ms |
| CPU onDraw P95 / P99 | 0.408 / 1.485 ms | 0.567 / 0.856 ms | 0.819 / 2.609 ms |
| Estimated bitmap + encoded bytes (ORIGINAL) | 138,128 | 452,963 | 452,963 |

Five repeat samples after one warmup, same verified bytes, 480×270, profileable build, three-second playback. Both cache arms hit 5/5; all draw rates were about 30/s. The cached official control can be faster on a hit; the value of Next is ownership, coalescing, bounded cache/scheduling and recycling. These estimates are not total process memory; CPU recording is not GPU presentation. [Method and limitations](docs/release-evidence/2026-12-25/pixel8-api37-benchmark.json).

## Capabilities by version

<!-- SYNC:FEATURES:BEGIN -->
| Capability | Availability | Evidence / boundary |
|---|---|---|
| Resource ownership and byte budgets | Maven 0.1.4 | ResourceLease, ByteSizedCache and lifecycle binding keep active client leases valid through cache eviction. Cache limits are estimates, not process memory caps. |
| Coalescing and disk prefetch | Maven 0.1.4 | Same request key shares preparation; prefetchToDisk(URL) warms encoded bytes without bitmap or SoundPool sample allocation. |
| Decode safety and sampling | Maven 0.1.4 | P0 canonical path containment, ZIP and decode admission limits, validated playback FILE publication and ORIGINAL / SMALL / MEDIUM opt-in sampling tiers. |
| Canvas rendering and independent audio | Maven 0.1.4 | FloatArray(11) frame data, reusable full-size matte buffers, per-Drawable audio streams, forward cue crossing and static/off-screen audio suppression; not a new GPU renderer. |
| Dynamic content and legacy migration | Maven 0.1.4 | Latest-request image replacement, inverse-transformed rectangular hit regions and legacy import/XML-preserving svga-compat; validate actual assets and API behavior. |
| P1 renderer scratch reuse | main source | Reusable sprite/matte slots; guarded custom draw clear/rebind and nested draw; fully published per-shape/clip Paths. Full matte bounds retained. |
| P2 foreground-first memory prefetch | main source | Up to 16 distinct speculative keys per loader, exact-key foreground promotion/merging, no interruption of running decode; retirement outside loader lock. |
| P2 viewport and local diagnostics | main source | Host-set viewportVisible, diagnostics counters and onFirstFrameDrawn CPU completion; not automatic viewport polling, GPU presentation or uploaded telemetry. |
| Audio hot path and cache eviction safety | main source | Register shared streams on entry and unregister on last stream/stop; recheck queued URL cache hits under the keyed read lock, coalesce one genuine-miss fallback, and protect ZIP publication through its first decode. |
<!-- SYNC:FEATURES:END -->

**Audio lifecycle:** initialize the shared pool before preparing audio assets. Global `SVGASoundManager.release()` is a teardown operation, not a pause: stop/clear views and release their cache owners first, then re-prepare assets after reinitializing.


## Real-Device Benchmark Highlights (Pixel 8 / API 37, v0.1.3)

Measured on Pixel 8 (API 37) with identical `0.1.3` debug APK, 1 warmup, 5 load samples, and 3s playback window ([full dataset & methodology](docs/benchmarks/RESULTS.md)):

| Scenario | Implementation | Warmed Parse Median | Reload Median | Process PSS Delta |
|---|---|---:|---:|---:|
| `Castle.svga` (`NORMAL`, 480×270) | **SVGA-Next `0.1.3`** | 56.28 ms | **0.133 ms** | +8.41 MiB |
| `Castle.svga` (`NORMAL`, 480×270) | Official (`662d0dc`) | 67.75 ms | 60.557 ms | +7.83 MiB |
| `Castle.svga` (`LIST`, 6 Views) | **SVGA-Next `0.1.3`** | 44.78 ms | **0.048 ms** | +8.68 MiB |
| `Castle.svga` (`LIST`, 6 Views) | Official (`662d0dc`) | 67.85 ms | 66.506 ms | +8.03 MiB |
| `matteRect.svga` (`NORMAL`, Matte) | **SVGA-Next `0.1.3`** | 20.40 ms | **0.119 ms** | **+1.70 MiB** |
| `matteRect.svga` (`NORMAL`, Matte) | Official (`662d0dc`) | 24.00 ms | 21.459 ms | **+27.35 MiB** |
| `heartbeat.svga` (`NORMAL`, Audio) | **SVGA-Next `0.1.3`** | 698.36 ms | **0.124 ms** | +8.06 MiB |
| `heartbeat.svga` (`NORMAL`, Audio) | Official (`662d0dc`) | 731.00 ms | 712.777 ms | +2.84 MiB |

> [!NOTE]
> Historical reload differences (`0.048–0.166 ms` vs `21.46–712.78 ms`) primarily come from `SvgaLoader` memory cache hits & `ResourceLease.fork()`, skipping repeated decoding and `SoundPool` reconstruction. The 3-second matte PSS delta was +1.70 MiB vs +27.35 MiB upstream; not a retained-memory, peak-memory or leak measurement. Castle single-view CPU onDraw P95 was 5.777 ms Next vs 3.286 ms official. These samples do not establish universal acceleration or equal-quality repeat-load differences.

## Modules

| Module | Responsibility | Key Entry Points |
|---|---|---|
| `svga-core` | Pure Kotlin ownership & caching (no Android types) | `ResourceLease` → `ByteSizedCache` → `GenerationGate` |
| `svga-player` | Format parsing, sampling, Canvas rendering, dynamic entities & audio | `SVGAParser` → `SVGAVideoEntity` → `SVGADrawable` → `SVGACanvasDrawer` |
| `svga-runtime` | Android loader, request coalescing, cancellation & lifecycle-aware view | `SvgaLoader` → `ManagedSvgaImageView` |
| `svga-compat` | 0-code-change drop-in compatibility layer for legacy `com.opensource.svgaplayer` | `SVGAImageView` → `SVGAParser` → `SVGAActivitiesCache` |
| `sample` | Interactive demos (Dynamic Avatar/Nickname/SVIP, RecyclerView list, Profiler labs, Compat) | `MainActivity`, `RuntimeLabActivity`, `PerformanceActivity`, etc. |
| `benchmark-upstream` | Pinned upstream source snapshot (`662d0dc`) for side-by-side benchmarking | `SVGAParser` → `SVGADrawable` |

Further reading: [English demo guide](docs/DEMO.md) · [Architecture](docs/ARCHITECTURE.md) · [Migration Guide](docs/MIGRATION.md) · [Upstream Changes](docs/UPSTREAM.md) · [Design Reference](docs/DESIGN-REFERENCE.md) · [Validation](docs/VALIDATION.md)

## Quick Start

### 1. Maven Central or local build

```sh
./gradlew :svga-core:publishToMavenLocal :svga-player:publishToMavenLocal :svga-runtime:publishToMavenLocal :svga-compat:publishToMavenLocal
```

Use `mavenCentral()` for the published release. For a source build only, run the command above and use `mavenLocal()` with version `0.1.5` (local candidate); it does not overwrite 0.1.4. Choose your integration mode:

```kotlin
// Option A (Recommended for new projects): Modern runtime with lease ownership & ManagedSvgaImageView
implementation("io.github.rendonglugit:svga-runtime:0.1.4")

// Option B (0-code-change migration): Drop-in replacement keeping com.opensource.svgaplayer.*
implementation("io.github.rendonglugit:svga-compat:0.1.4")
```

For local source use after publishToMavenLocal, replace the selected module version with `0.1.5` (local candidate) (not a Central artifact).

### 2. Initialize Global `SvgaLoader` (Application)

```kotlin
class MainApplication : Application() {
    companion object {
        lateinit var svgaLoader: SvgaLoader
            private set
    }

    override fun onCreate() {
        super.onCreate()
        // Required if your animations contain audio
        SVGASoundManager.init()

        // Global singleton loader so memory cache & request coalescing work across screens
        val config = SvgaConfig(memoryCacheBytes = 64L * 1024 * 1024)
        svgaLoader = SvgaLoader(this, config)

        SVGALogger.setLogEnabled(BuildConfig.DEBUG)
    }
}
```

> [!IMPORTANT]
> Keep `SvgaLoader` as an application-wide singleton. Do **not** create and `close()` a new `SvgaLoader` per view or screen, or cross-view cache hits and request coalescing will be lost.

Register `MainApplication` as the application class in the manifest; import `dev.svganext.runtime.*`, `dev.svganext.player.SVGASoundManager`, and `dev.svganext.player.utils.log.SVGALogger`.

### 3. Use `ManagedSvgaImageView`

```xml
<dev.svganext.runtime.ManagedSvgaImageView
    android:id="@+id/svgaView"
    android:layout_width="200dp"
    android:layout_height="200dp"
    app:autoPlay="true"
    app:loopCount="0"
    app:fillMode="Forward" />
```

> [!NOTE]
> `ManagedSvgaImageView` intentionally disables XML `app:source` auto-parsing so every loaded entity goes through explicit `ResourceLease` ownership.

```kotlin
val request = SvgaRequest(source = SvgaSource.Asset("heartbeat.svga"))

svgaView.onLoaded = { /* Decoded and bound */ }
svgaView.onLoadError = { error -> /* Handle decode/network error */ }
svgaView.bind(MainApplication.svgaLoader, request)

// With per-view dynamic content (never share an SVGADynamicEntity across views)
val dynamic = SVGADynamicEntity().apply {
    setDynamicText("SVGA-Next", textPaint, "nickname")
    setDynamicImage(avatarBitmap, "avatar")
}
svgaView.bind(MainApplication.svgaLoader, SvgaRequest(SvgaSource.Asset("dynamic_gift.svga")), dynamic)

// Release on ViewHolder recycle or screen teardown
svgaView.clearRequest()
```

### 4. Headless Loading & Disk Prefetch

```kotlin
// Manual lease management without a View
val handle = MainApplication.svgaLoader.load(request) { result ->
    result.onSuccess { lease ->
        try {
            val entity = lease.value
            // Use entity while lease is open...
        } finally {
            lease.close() // Never call entity.clear() directly
        }
    }
}
handle.cancel() // Cancels undelivered load

// Pure disk prefetch (no Bitmap/SoundPool allocation)
val cancelPrefetch = SVGAParser(context).prefetchToDisk(java.net.URL(url)) { result ->
    result.onSuccess { /* Ready on disk */ }
}
```

**Main-branch only:** see [P1/P2 API and limits](docs/P1-P2.md) for opt-in `loader.prefetch()`, `view.viewportVisible`, local `loader.diagnostics()`, and `view.onFirstFrameDrawn`. These APIs are not in Maven 0.1.4.

### 5. Zero-Code-Change Migration (`svga-compat`)

Use dependency substitution in the consuming module, preserving Kotlin/Java imports and XML. Validate actual asset behavior and API usage before production:

```kotlin
// app/build.gradle.kts (consuming module)
configurations.configureEach {
    resolutionStrategy.dependencySubstitution {
        substitute(module("com.github.yyued:SVGAPlayer-Android"))
            .using(module("io.github.rendonglugit:svga-compat:0.1.4"))
            .because("Upgrade to SVGA-Next high-performance runtime without code changes")
    }
}
```

See [MIGRATION.md](docs/MIGRATION.md) for full comparison across `svga-compat`, `svga-player`, and `svga-runtime`.

## Building & Testing

Requires JDK 17+ and Android SDK 35:

```sh
./gradlew :svga-core:test :svga-player:testDebugUnitTest :svga-runtime:testDebugUnitTest :svga-compat:testDebugUnitTest :sample:testDebugUnitTest
./gradlew :sample:assembleDebug :sample:assembleBenchmark :svga-player:assembleRelease :svga-runtime:assembleRelease :svga-compat:assembleRelease
```

The sample uses the local project modules directly. Debug APK is for exploring features, the non-debuggable shell-profileable benchmark APK is for real-device traces. The workbench includes a source version and persistent language switch. See [Demo verification guide](docs/DEMO.md) and [Android Weekly submission notes](docs/ANDROID-WEEKLY.md).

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

## License & Attribution

- Upstream baseline: [`svga/SVGAPlayer-Android`](https://github.com/svga/SVGAPlayer-Android) pinned at `662d0dc11824e35a3f3fcd247f491efce2bf5ec5` (Apache-2.0).
- Original notices are preserved in [NOTICE](NOTICE) and [LICENSE](LICENSE). All new `svga-core`, `svga-runtime`, and `svga-compat` modules are licensed under Apache-2.0.
- Contributions are welcome — see [CONTRIBUTING.md](CONTRIBUTING.md).
