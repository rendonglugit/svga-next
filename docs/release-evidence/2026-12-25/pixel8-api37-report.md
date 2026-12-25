# Physical Device Acceptance Report — Pixel 8 (Android 17 / API 37)

- **Date**: 2026-12-25
- **Source commit**: `db22a12d830ed66164e6c56938d8fc6e3c837f5f` (local checkout `0.1.5-SNAPSHOT`)
- **Source fingerprint (`tools/release_gate.py --fingerprint`)**: `aec6e120020797a11587e34e3db82e102f04adc90dad31560ecb681eb6b328bc`
- **Device**: Google Pixel 8 (`shiba`), Android 17, SDK 37, `arm64-v8a`
- **APKs tested**:
  - `sample-debug.apk` SHA-256: `506fa13cd86423fcd196ea249f0b6ec084aa8866bfdd3b65e33618548c9d4db9`
  - `sample-debug-androidTest.apk` SHA-256: `605492c37b0826ba03e4b73891369bf1052df4e0683ad272969fbcf869605c06`
  - `sample-benchmark.apk` SHA-256: `0fb7821757db42ab770abd348a38f510f27d1e4f84b05be94b56fe0da3e7dec0`

## 1. Instrumented Tests (`:sample:connectedDebugAndroidTest`)

- Result: **10/10 passed** (0 failed, 0 errors, 0 skipped), validated with `python3 tools/device_smoke_report.py --require-demo`.
- Original XML: `docs/release-evidence/2026-12-25/TEST-Pixel_8-17-sample.xml`

## 2. Priority Matrix Observations

1. **Audio lifecycle (`CompatDemoActivity` + `jojo_audio.svga`)**
   - Active playback: `dumpsys media.audio_flinger` observed active SoundPool tracks (`10 Tracks of which 2 are active`).
   - Background (`KEYCODE_HOME`): active tracks dropped immediately (`10 Tracks of which 0 are active`).
   - Resume + `Stop All Views & Evict Current Cache`: `isReleased=true`; zero fatal/audio errors in `logcat`.
2. **List stress, 10x rapid fling & memory recovery (`sample-benchmark.apk` / `ListPerformanceActivity`)**
   - 30s SVGA-Next mixed-asset stress: `ready=1187`, `failed=0`, `firstDrawCpuSamples=1029`, `firstDrawCpuP95Ms=19.56`, `firstDrawCpuP99Ms=20.90`.
   - `STRESS_SAMPLE` cache/live: `3 entries / 4981 KiB`; `javaMiB` `4.2–10.5 MiB`; `nativeMiB` `29.7–45.2 MiB`.
   - After 10 rapid fling rounds (`dumpsys meminfo`): `TOTAL PSS = 169,911 KB`, `Native Heap = 24,548 KB`, `Views = 140`.
   - After exiting list (`dumpsys meminfo`): `TOTAL PSS = 161,910 KB`, `Native Heap = 23,792 KB`, `Views = 56`.
3. **Matte, dynamic replacement & downsampling (`DynamicDemoActivity`, `DownsamplePerformanceActivity`)**
   - `dynamicTemplateEditsAndTwoViewIsolation` passed on device.
   - `DownsamplePerformanceActivity` (64x64 dp / 168x168 px): SVGA-Next target-size estimate `3109 KB` vs official full-resolution `5017 KB`.
4. **Runtime Lab & three-engine benchmark (`sample-benchmark.apk` / `PerformanceActivity`)**
   - `runtimeLabColdWarmPromotionViewportAndCancellation` passed on device.
   - `heartbeat.svga`, `NORMAL` scenario, 5 samples, 480x270 px (`docs/release-evidence/2026-12-25/pixel8-api37-benchmark.json`):
     - `svga-next`: decode median/P95 `583.44 / 755.93 ms`, repeat `0.07 / 0.39 ms` (`5/5` hits), `onDraw` P95 `0.41 ms`, main-thread P95 `16.75 ms`, bitmap+encoded `0.13 MiB`, repeat cache weight `189.95 KiB`.
     - `official`: decode median/P95 `657.53 / 697.13 ms`, repeat `680.93 / 782.98 ms` (`0/5` hits), `onDraw` P95 `0.57 ms`, main-thread P95 `16.74 ms`, bitmap+encoded `0.43 MiB`.
     - `official-cache`: completed (`5/5` hits, `onDraw` P95 `0.82 ms`).
- **Logcat**: zero `FATAL`, `ANR`, `OutOfMemoryError`, or `ConcurrentModificationException`.
