# SVGA-Next

<p align="center">
  <strong>Next-Generation High-Performance, Lifecycle-Aware, Resource-Safe SVGA Player &amp; Resource Runtime for Android</strong>
</p>

<p align="center">
  <a href="README.md">English</a> | <a href="README.zh-CN.md">简体中文</a> | <a href="https://rendonglugit.github.io/svga-next/">GitHub Pages</a>
</p>

<p align="center">
  <img src="https://img.shields.io/badge/version-0.1.4-blue.svg" alt="Version 0.1.4" />
  <img src="https://img.shields.io/badge/license-Apache--2.0-green.svg" alt="License Apache-2.0" />
  <img src="https://img.shields.io/badge/Android-API%2021%2B%20(Compile%2035)-brightgreen.svg" alt="Android API" />
  <img src="https://img.shields.io/badge/Kotlin-2.1.0-purple.svg" alt="Kotlin 2.1.0" />
</p>

---

> Release 0.1.4 includes P0 reliability hardening and optional SMALL/MEDIUM decode tiers. Available on [Maven Central](https://central.sonatype.com/artifact/io.github.rendonglugit/svga-compat/0.1.4). The historical 0.1.3 benchmark results are unchanged. See [P0 validation and limits](docs/P0-RELIABILITY.md).
> **Main (0.1.5-SNAPSHOT) is ahead of Maven 0.1.4:** P1 renderer scratch reuse, P2 opt-in foreground/speculative scheduling and local diagnostics, and the redesigned sample workbench are [unreleased source changes](docs/P1-P2.md). No new device performance number is claimed.

**SVGA-Next** is an independently maintained, modern Android SVGA playback and resource management library. Its rendering engine is refactored from the Apache-2.0 official `SVGAPlayer-Android` (`662d0dc`), while the resource management layer is built from scratch with explicit reference-counted ownership (`ResourceLease`), byte-sized LRU caching (`ByteSizedCache`), in-flight request coalescing, and lifecycle-aware view binding (`ManagedSvgaImageView`).

It uses an independent `dev.svganext.*` namespace so it can run side-by-side with legacy `com.opensource.svgaplayer`, or use `svga-compat` for import/XML-preserving migration. Validate business assets, callback/audio behavior and decode limits before production rollout; API compatibility is not a guarantee that every asset or behavior is identical.

## Why SVGA-Next?

- **Explicit Ownership (`ResourceLease`)**: Every successful load transfers an independent client lease. Cache eviction never invalidates actively playing views; cancellation releases undelivered leases cleanly.
- **Byte-Sized LRU Cache & Active Protection**: Budgets cache ownership by estimated bitmap, encoded, frame and shape data (`ByteSizedCache`) with an entry count cap; this is not a hard process memory limit. In-use animations are never evicted while playing; idle entries expire cleanly.
- **Request Coalescing & Pure Disk Prefetch**: Concurrent requests for the same source share a single decode/download. `prefetchToDisk` warms disk cache without allocating Bitmaps or `SoundPool` samples.
- **Flattened Frame Data & Reduced Frame Allocations**: `SVGAVideoSpriteFrameEntity` packs affine matrix, alpha, and layout bounds into an unboxed `FloatArray(11)`, reducing per-frame `Matrix` and `SVGARect` objects during parsing; draw-time allocations still exist.
- **Fine-Grained I/O & Atomic Cache Staging**: Per-key `KeyedFileLocks` replace the global file lock; `publishCacheFile` and temp-dir staging prevent half-written/corrupt disk caches (with automatic self-healing).
- **Matte Allocation Fix**: Reuses `shareMatteCanvas` / `sharedMatteBitmap` instead of reallocating matte bitmaps every frame (`+1.70 MiB` PSS vs `+27.35 MiB` upstream in 3s matte playback).
- **Independent Audio Stream Tracking**: Each `SVGADrawable` tracks its own audio `streamId`, and `SVGASoundManager` validates pool generation atomically so shared entities can stop audio independently.
- **0-Code-Change Compatibility (`svga-compat`)**: Keeps `com.opensource.svgaplayer.*` package names, XML `app:source`, `SVGAActivitiesCache`, Safe-Clear protection, and `@JvmStatic` Java interop.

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
> Reload speedups (`0.048–0.166 ms` vs `21.46–712.78 ms`) come from `SvgaLoader` memory cache hits & `ResourceLease.fork()`, skipping repeated decoding and `SoundPool` reconstruction. On `matteRect.svga`, fixing upstream's uncached matte bitmap allocation reduces PSS growth from `+27.35 MiB` to `+1.70 MiB`.

## Modules

| Module | Responsibility | Key Entry Points |
|---|---|---|
| `svga-core` | Pure Kotlin ownership & caching (no Android types) | `ResourceLease` → `ByteSizedCache` → `GenerationGate` |
| `svga-player` | Format parsing, sampling, Canvas rendering, dynamic entities & audio | `SVGAParser` → `SVGAVideoEntity` → `SVGADrawable` → `SVGACanvasDrawer` |
| `svga-runtime` | Android loader, request coalescing, cancellation & lifecycle-aware view | `SvgaLoader` → `ManagedSvgaImageView` |
| `svga-compat` | 0-code-change drop-in compatibility layer for legacy `com.opensource.svgaplayer` | `SVGAImageView` → `SVGAParser` → `SVGAActivitiesCache` |
| `sample` | Interactive demos (Dynamic Avatar/Nickname/SVIP, RecyclerView list, Profiler labs, Compat) | `MainActivity`, `DynamicDemoActivity`, `CompatDemoActivity` |
| `benchmark-upstream` | Pinned upstream source snapshot (`662d0dc`) for side-by-side benchmarking | `SVGAParser` → `SVGADrawable` |

Further reading: [English demo guide](docs/DEMO.md) · [Architecture](docs/ARCHITECTURE.md) · [Migration Guide](docs/MIGRATION.md) · [Upstream Changes](docs/UPSTREAM.md) · [Design Reference](docs/DESIGN-REFERENCE.md) · [Validation](docs/VALIDATION.md)

## Quick Start

### 1. Maven Central or local build

```sh
./gradlew :svga-core:publishToMavenLocal :svga-player:publishToMavenLocal :svga-runtime:publishToMavenLocal :svga-compat:publishToMavenLocal
```

Use `mavenCentral()` for the published release. For a source build only, run the command above and use `mavenLocal()` with version `0.1.5-SNAPSHOT`; it does not overwrite 0.1.4. Choose your integration mode:

```kotlin
// Option A (Recommended for new projects): Modern runtime with lease ownership & ManagedSvgaImageView
implementation("io.github.rendonglugit:svga-runtime:0.1.4")

// Option B (0-code-change migration): Drop-in replacement keeping com.opensource.svgaplayer.*
implementation("io.github.rendonglugit:svga-compat:0.1.4")
```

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
    setDynamicText("SVGA-Next", textPaint, "banner")
    setDynamicImage(avatarBitmap, "99")
}
svgaView.bind(MainApplication.svgaLoader, request, dynamic)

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
val cancelPrefetch = SVGAParser(context).prefetchToDisk(url) { result ->
    result.onSuccess { /* Ready on disk */ }
}
```

**Main-branch only:** see [P1/P2 API and limits](docs/P1-P2.md) for opt-in `loader.prefetch()`, `view.viewportVisible`, and local `loader.diagnostics()`. These APIs are not in Maven 0.1.4.

### 5. Zero-Code-Change Migration (`svga-compat`)

Replace the upstream dependency via Gradle dependency substitution without changing any Kotlin/Java imports or XML layouts:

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
./gradlew :svga-core:test :svga-player:testDebugUnitTest :svga-runtime:testDebugUnitTest :svga-compat:testDebugUnitTest
./gradlew :sample:assembleDebug :svga-player:assembleRelease :svga-runtime:assembleRelease :svga-compat:assembleRelease
```

The sample APK (`sample/build/outputs/apk/debug/sample-debug.apk`) uses the local P1/P2 project modules directly. Switch between English and Simplified Chinese on the workbench. See [Demo verification guide](docs/DEMO.md).
- **Next Runtime Lab**: Inspect real cache/coalescing/prefetch and viewport ownership behavior, ready latency and first CPU draw without presenting synthetic FPS.

Other labs include:
- **Profiler Labs (main)**: Single-view, fullscreen, 64dp downsample and three-engine 30s local RecyclerView stress; original-resolution decode and identical viewport sizes for the list.
- **Automated Benchmark Suite**: Next / pinned official `662d0dc` / official + entity cache, with JSON export, P95/P99 CPU observations and a separate API 31+ [Perfetto trace workflow](docs/P1-P2.md).
- **Dynamic Entity Demo (`DynamicDemoActivity`)**: Dynamic avatar, auto-shrinking nickname + SVIP badge via `setDynamicImage`, layer visibility (`setHidden`), click hit-testing (`setClickArea`), and dual-view isolation.
- **Compat Demo (`CompatDemoActivity`)**: Legacy `com.opensource.svgaplayer` API compatibility & Safe-Clear verification.

## License & Attribution

- Upstream baseline: [`svga/SVGAPlayer-Android`](https://github.com/svga/SVGAPlayer-Android) pinned at `662d0dc11824e35a3f3fcd247f491efce2bf5ec5` (Apache-2.0).
- Original notices are preserved in [NOTICE](NOTICE) and [LICENSE](LICENSE). All new `svga-core`, `svga-runtime`, and `svga-compat` modules are licensed under Apache-2.0.
- Contributions are welcome — see [CONTRIBUTING.md](CONTRIBUTING.md).
