# Physical Device Acceptance Report — vivo V2445A (Android 15 / API 35)

- **Date**: 2026-12-25
- **Source commit**: `db22a12d830ed66164e6c56938d8fc6e3c837f5f` (local checkout `0.1.5-SNAPSHOT`)
- **Source fingerprint (`tools/release_gate.py --fingerprint`)**: `aec6e120020797a11587e34e3db82e102f04adc90dad31560ecb681eb6b328bc`
- **Device**: vivo V2445A (`PD2445`), Android 15, SDK 35, `arm64-v8a`
- **APKs tested**:
  - `sample-debug.apk` SHA-256: `506fa13cd86423fcd196ea249f0b6ec084aa8866bfdd3b65e33618548c9d4db9`
  - `sample-debug-androidTest.apk` SHA-256: `605492c37b0826ba03e4b73891369bf1052df4e0683ad272969fbcf869605c06`
  - `sample-benchmark.apk` SHA-256: `0fb7821757db42ab770abd348a38f510f27d1e4f84b05be94b56fe0da3e7dec0`

## 1. Instrumented Tests (`am instrument` on device)

- `DeviceStabilityTest`: **3/3 passed** (`1.826s`).
- `DemoJourneyTest` targeted journeys (launched with `MainActivity` brought to foreground before each case due to OriginOS background-launch policy):
  - `runtimeLabColdWarmPromotionViewportAndCancellation`: **passed** (`4.844s`).
  - `dynamicTemplateEditsAndTwoViewIsolation`: **passed** (`3.644s`).
  - `compatSafeClearAndFrameExtraction`: **passed** (`4.874s`).

## 2. Priority Matrix Observations

1. **Audio lifecycle (`CompatDemoActivity` + `jojo_audio.svga`)**
   - Active playback: `dumpsys media.audio_flinger` observed active SoundPool tracks (`6 Tracks of which 2 are active`).
   - Background (`KEYCODE_HOME`): active tracks dropped immediately (`6 Tracks of which 0 are active`).
   - Resume + `Stop All Views & Evict Current Cache`: `isReleased=true`; zero fatal/audio errors in `logcat`.
2. **List stress, 10x rapid fling & memory recovery (`sample-benchmark.apk` / `ListPerformanceActivity`)**
   - 30s SVGA-Next mixed-asset stress: `ready=1238`, `failed=0`, `firstDrawCpuSamples=1112`, `firstDrawCpuP95Ms=19.57`, `firstDrawCpuP99Ms=20.45`.
   - `STRESS_SAMPLE` cache/live: `3 entries / 4981 KiB`.
   - After 30s stress (`dumpsys meminfo`): `TOTAL PSS = 155,152 KB`, `Native Heap = 37,996 KB`, `Views = 96`.
   - After 10 rapid fling rounds (`dumpsys meminfo`): `TOTAL PSS = 127,739 KB`, `Native Heap = 38,164 KB`, `Views = 96`.
   - After exiting list (`dumpsys meminfo`): `TOTAL PSS = 65,933 KB`, `Native Heap = 32,840 KB`, `Views = 24`.
3. **Matte, dynamic replacement & downsampling (`DynamicDemoActivity`, `DownsamplePerformanceActivity`)**
   - `dynamicTemplateEditsAndTwoViewIsolation` passed on device.
   - `DownsamplePerformanceActivity` (64x64 dp / 192x192 px): SVGA-Next target-size estimate `4605 KB` vs official full-resolution `5017 KB`.
4. **Runtime Lab & three-engine benchmark (`sample-benchmark.apk` / `PerformanceActivity`)**
   - `runtimeLabColdWarmPromotionViewportAndCancellation` passed on device.
   - `heartbeat.svga`, `NORMAL` scenario, 5 samples, 480x270 px (`Benchmark complete · V2445A / API 35` UI table):
     - `svga-next`: decode median/P95 `731.81 / 739.90 ms`, repeat `0.14 / 0.40 ms` (`5/5` hits), draw/source FPS `29.98 / 30`, `onDraw` P95 `0.43 ms`, main-thread P95 `16.63 ms`, bitmap+encoded `0.13 MiB`, repeat cache weight `189.95 KiB`, Java heap change `4.22 MiB`, PSS change `6.95 MiB`.
     - `official`: decode median/P95 `708.71 / 739.40 ms`, repeat `704.86 / 743.31 ms` (`0/5` hits), draw/source FPS `30.00 / 30`, `onDraw` P95 `0.77 ms`, main-thread P95 `16.62 ms`, bitmap+encoded `0.43 MiB`, Java heap change `6.82 MiB`, PSS change `8.54 MiB`.
- **Logcat**: zero `FATAL`, `ANR`, `OutOfMemoryError`, or `ConcurrentModificationException`.
