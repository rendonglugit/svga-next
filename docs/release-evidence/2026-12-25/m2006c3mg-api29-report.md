# Physical Device Acceptance Report — M2006C3MG / Redmi 9C (Android 10 / API 29)

- **Date**: 2026-12-25
- **Source commit**: `db22a12d830ed66164e6c56938d8fc6e3c837f5f` (local checkout `0.1.5-SNAPSHOT`)
- **Source fingerprint (`tools/release_gate.py --fingerprint`)**: `aec6e120020797a11587e34e3db82e102f04adc90dad31560ecb681eb6b328bc`
- **Device**: Xiaomi/Redmi M2006C3MG (`angelica_global`), Android 10, SDK 29, `armeabi-v7a`
- **APKs tested**:
  - `sample-debug.apk` SHA-256: `506fa13cd86423fcd196ea249f0b6ec084aa8866bfdd3b65e33618548c9d4db9`
  - `sample-debug-androidTest.apk` SHA-256: `605492c37b0826ba03e4b73891369bf1052df4e0683ad272969fbcf869605c06`
  - `sample-benchmark.apk` SHA-256: `0fb7821757db42ab770abd348a38f510f27d1e4f84b05be94b56fe0da3e7dec0`

## 1. Instrumented Tests (`:sample:connectedDebugAndroidTest`)

- Result: **10/10 passed** (0 failed, 0 errors, 0 skipped), validated with `python3 tools/device_smoke_report.py --require-demo`.
- Original XML: `docs/release-evidence/2026-12-25/TEST-M2006C3MG-10-sample.xml`

## 2. Priority Matrix Observations

1. **Audio lifecycle (`CompatDemoActivity` + `jojo_audio.svga`)**
   - Active playback: `dumpsys media.audio_flinger` observed active SoundPool tracks (`6 Tracks of which 2 are active`).
   - Background (`KEYCODE_HOME`): active tracks dropped immediately (`6 Tracks of which 0 are active`).
2. **List stress, 10x rapid fling & memory recovery (`sample-benchmark.apk` / `ListPerformanceActivity`)**
   - 30s SVGA-Next mixed-asset stress: `ready=1187`, `failed=0`, `firstDrawCpuSamples=927`, `firstDrawCpuP95Ms=56.71`, `firstDrawCpuP99Ms=66.99`.
   - `STRESS_SAMPLE` cache/live: `3 entries / 4981 KiB`; `javaMiB` `3.0–6.1 MiB`; `nativeMiB` `19.0–25.4 MiB`.
   - After 30s stress (`dumpsys meminfo`): `Native Heap = 16,112 KB`, `Views = 97`.
   - After 10 rapid fling rounds (`dumpsys meminfo`): `Native Heap = 14,900 KB`, `Views = 97`.
   - After exiting list (`dumpsys meminfo`): `Native Heap = 14,440 KB`, `Views = 25`.
3. **Matte, dynamic replacement & downsampling**
   - `dynamicTemplateEditsAndTwoViewIsolation` and `profilerNormalFullscreenAndDownsample` passed in the 10/10 instrumented run on device.
4. **Runtime Lab & three-engine benchmark (`sample-benchmark.apk` / `PerformanceActivity`)**
   - `runtimeLabColdWarmPromotionViewportAndCancellation` and `threeEngineBenchmarkProducesFreshReport` passed in the 10/10 instrumented run on device.
   - `heartbeat.svga`, `NORMAL` scenario, 5 samples (`SVGA-Next` column observed on device): decode median/P95 `1074.17 / 1139.06 ms`, repeat `0.28 / 0.57 ms` (`5/5` hits), draw/source FPS `29.98 / 30`, `onDraw` P95 `0.35 ms`, main-thread P95 `16.37 ms`, bitmap+encoded `0.13 MiB`, repeat cache weight `189.95 KiB`, Java heap change `3.01 MiB`, PSS change `5.91 MiB`.
- **Logcat**: zero `FATAL`, `ANR`, `OutOfMemoryError`, or `ConcurrentModificationException`.
