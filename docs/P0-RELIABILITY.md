# P0 reliability hardening (0.1.4)

Baseline: `3a262c6719d39c4b3472d7774b02e3001d0cc172`. Keep the existing Canvas renderer and default decode quality. Release 0.1.4 contains these changes; the historical 0.1.3 artifacts and benchmarks remain immutable.

| Defect | Contract and regression coverage |
|---|---|
| Image path escapes material | Canonical containment for declared image names, fallback keys and disk cache keys; reject outside paths without reading them. Synthetic internal/parent/absolute image references. |
| Compressed bytes do not bound decoded allocation | Probe image header even for original quality. Admit bounded bitmap pixels, aggregate decoded bitmap estimate, model/byte copies and shared in-flight work. Rejection never changes sampling silently. Synthetic image and aggregate limits, shared reservation and queued cancellation. |
| Compat sampling reused wrong entity | Snapshot decoder settings on request, separate typed source/width/height cache and flight keys. Original legacy lookup remains preferred, all variants within shared cache budget. Deterministic multi-size/coalescing test. |
| Raw FILE cache poisoned | Optional raw publication after successful format/image validation (disk-only prefetch retains its explicitly unvalidated-by-playback contract). On corrupt cached bytes remove only unchanged bytes; subsequent request can download. Admission/cancellation/OOM do not delete valid data. Corruption/retry and admission preservation tests. |
| Audio skipped on dropped frame / replayed by redraw | A visible forward View's animator crosses cue starts once, skips expired cues, and stops independent streams; explicit seek/range/repeat reset traversal. Reverse View playback is muted; hidden/detached/static states do not replay audio. Fake-stream and lifecycle tests. |
| Managed clear / static frame | `clear()` closes the binding and lease; drawable detached before final close. Static first frame does not start animator or sound; reentrant observer cannot tear down a new binding. Focused lifecycle tests. |
| Dynamic results and hit areas | Latest URL or caller bitmap wins; clear invalidates pending URL work; bounded download and main-thread delivery. Click area follows inverse transform of visible image rectangle, in topmost order, not stale frame/off-screen geometry. Deterministic queue, cancellation, budget and matrix tests. |

## Configuration
```kotlin
SVGAParser.setDecodeLimits(SvgaDecodeLimits(
    maxInputBytes = 32 * 1024 * 1024,
    maxInflatedBytes = 128 * 1024 * 1024,
    maxZipEntries = 4096,
    maxBitmapPixels = 32L * 1024 * 1024,
    maxDecodedBitmapBytes = 96L * 1024 * 1024,
    maxInFlightBytes = 256L * 1024 * 1024,
))
```

Limits are process-wide for future work; all limits must be positive. They are admission estimates, not measurements of Java heap, native audio, GPU, or all active/cache-owned entities. Encoded data charged conservatively for buffer growth/copies; shared URL data holds one reservation across queued decodes. Large legitimate assets can exceed the combined in-flight budget even if they meet individual limits; adjust with device measurements instead of disabling limits. Caller-owned bitmaps and drawable transient buffers are outside in-flight accounting. Audio preparation has a finite 30-second terminal deadline. SoundPool cannot sample-accurately seek a missed cue; when progress crosses its start and stays within its range it begins late, and a fully elapsed cue is skipped. Reverse mute is explicit. Hit regions are transformed rectangles, not per-pixel alpha/matte or shape testing.

## Verification
Use the existing Android CI job (all module unit tests, source audit, debug and benchmark APK, release AARs). Focused regression classes include `P0ParserSafetyTest`, `PlaybackLifecycleTest`, `ManagedViewClearTest`, `DynamicImageAndHitAreaTest`, compat and core cache tests. No new native-device performance results; the prior debug benchmark remains historical. This change does not claim a hard OOM guarantee, native audio timing equivalence or universal FPS improvement.

## Maven release 0.1.4

All four modules share one version: `svga-core`, `svga-player`, `svga-runtime`, `svga-compat` under `io.github.rendonglugit`. Use the runtime or compatibility dependency as appropriate, not both unless deliberately migrating namespaces. Normal main pushes do not publish: changing `.github/maven-release-version` to the matching project version explicitly requests publication; matching version tags and manual workflow dispatch remain supported. The release job rejects existing coordinates, runs the source audit and unit tests, checks signed publication artifacts and waits for Central Portal to report PUBLISHED. The 0.1.3 benchmark dataset remains historical.
