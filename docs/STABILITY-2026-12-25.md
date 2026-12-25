# SVGA-Next stability follow-up — 2026-12-25

Baseline: main [c480f9d](https://github.com/rendonglugit/svga-next/commit/c480f9dc9cef8510e509a05629020d0364c63838). Prior review: [REVIEW-2026-12-25.md](REVIEW-2026-12-25.md). This is a source-only stability iteration, not Maven 0.1.5. Retain the earlier review as historical evidence, including the reproduced custom-draw crash.

## Review findings and corrective action

| Area | Correction | Discriminating regression |
|---|---|---|
| P0 custom draw clear/rebind | Single Drawable draw traversal, abort on reentrant clear, deferred scratch disposal, nested draw ignored, Canvas save-stack restored on exceptions; invalidate incomplete hit geometry. | Native Canvas two-layer clear, rebind, nested/matte exception and repeated-draw parity. |
| P1 Path publication | Per-shape and clip Path constructed locally, fully initialized before one-time publication; no global scratch used by renderer. Keep Drawables and dynamic state thread-confined; independent Drawables may share retained immutable entities. | Parallel separate Drawable rendering compared with exact serial pixels for shared and independent shapes. |
| P1 Loader lock | Cache commit/pin and flight publication remain atomic; retirement and temporary lease release occur outside the Loader lock. Compat delivery pin remains protected while cache ownership retires outside the flight lock. | Blocking disposer, concurrent diagnostic/cache hit/cancel, eviction and close while leased. |
| P1 equal-quality benchmark | Repeat-load ORIGINAL across all three engines; scenario-sampled kernel separate. Export actual request/hit counts and estimates; do not imply upstream and Next cache estimates represent identical physical bytes. No asynchronous disk clear in warmed benchmark; only local assets receive an actual byte hash. | Parser frame-size spy across all three arms, real repeat counters and sample fixture pixel smoke. |
| P2 GC and prefetch experiment | Reuse a serial expiring GC worker, cancel obsolete Activity callbacks. Runtime Lab issues exact foreground match while prefetch is still queued and records real queue/start/join counts. | Cancel queued/posted GC callbacks and deterministic promotion before Looper drain. |
| Distribution | A fail-closed evidence gate and exact API Android emulator jobs precede publishing; after Central returns PUBLISHED and artifact byte comparison, create exact version tag and attach APK/checksums. | Python gate tests reject stale fingerprints, missing evidence, fabricated empty/duplicate reports, emulator-only or incomplete acceptance. |
| Additional cross-review: XML lifecycle | Cancel stale XML attribute decode; release privately decoded but uninstalled/replaced entities; safe compat adoption; resource, URI and bitmap setters cannot bypass old drawable / managed lease teardown. | Actual synthetic cached XML decode, pre-attach clear/replacement, lifecycle/ownership, native replacement and compat/managed regression tests. |
| Additional cross-review: exception cleanup | One throwing cancel or failed callback post cannot strand remaining requests, cache ownership or leases. Aggregate cleanup failures after independent cleanup; preserve fatal errors. | Inject cancellation failure and queued-then-throw post, verify all other waiters and final disposal. |
| Additional cross-review: audio generation | Atomic generation-bound SoundPool play/pause/resume/stop/volume/unload (retain public legacy API); stale numeric sample/stream IDs cannot target replacement pool. | Simulated replacement pool reusing IDs with positive same-generation controls and blocking native-operation/release race. No actual audio device measurement. |

No performance result is fabricated. The actual-device smoke harness covers three instrumented tests on a running Android framework, but **does not** certify hardware GPU frame timing, audio lifecycle, vendor-specific device behavior, or process memory recovery. See [RELEASE-STABILITY.md](RELEASE-STABILITY.md) for mandatory physical-device acceptance and versioned evidence. Current formal Maven artifacts remain 0.1.4; no new release marker or tag has been issued.

## Automated local regression

Second integrated JVM/Robolectric run: 208 tests (core 33, player 89, runtime 45, compat 17, sample 24), zero failures/errors/skips. This includes the real packaged gift fixture's native-graphics pixel check; SoundPool generation checks use controlled shadow pools, not device audio playback. Source-boundary audit: 173 source files. Seven Python release-gate/report validation tests passed. Debug and profileable Demo APKs, instrumentation test APK and player/runtime/compat Release AARs all assembled successfully. Remote Android workflow and emulator runs are separate evidence; do not claim their results until completed.

## Remote Android CI and emulator launcher correction (01:10 UTC+08)

- [Android verification 51626053233](https://github.com/rendonglugit/svga-next/actions/runs/51626053233) passed on exact source `4d8e49d`. The original CI test-report artifact confirms 208 JVM/Robolectric tests (33/89/45/17/24), zero failed and zero ignored; audit and build succeeded.
- [Device smoke 51626053272](https://github.com/rendonglugit/svga-next/actions/runs/51626053272) built both APKs on API 23 and 35 but both emulator-start jobs were cancelled. The original two artifacts show `emulator: command not found`. No instrumented tests ran and there is no device result. The Android SDK action had installed the emulator but its directory was not on PATH. The EXIT trap then waited on an unavailable device.
- The launcher now invokes the SDK emulator/adb by absolute path, pins the emulator serial, fails when the launch process exits, bounds ADB/cleanup and test waits, and preserves diagnostics and exact test-report validation. Eleven Python gate/harness tests (including four new synthetic executable/launch/error-path regressions) run successfully locally. These do not simulate actual Android framework test success; repeat the two real emulator jobs.

## Android API 35 smoke passed; API 23 full-framework readiness (01:40 UTC+08)

- [Android verification 51632159628](https://github.com/rendonglugit/svga-next/actions/runs/51632159628) passed on `68844ab`; downloaded CI report shows the same 208 tests, zero failures/ignored, and source audit/build passed.
- [Device smoke 51632159669](https://github.com/rendonglugit/svga-next/actions/runs/51632159669): API 35 completed **3/3**, zero failures/errors/skips, verified against the original XML and strict validator output. This is emulator evidence only.
- API 23 booted but its test APK installation failed (Ddmlib `Failed to install-write all apks`, original XML reports 0 tests). Its logcat shows first-boot /data encryption followed by `restart_framework` while the harness was beginning the test run. Therefore requiring only `sys.boot_completed` was premature. No API 23 application test result exists.
- The harness now requires two consecutive observations of boot completion, no pending minimal-framework encryption state, and a responsive Settings package lookup before installation. A synthetic regression covers the encryption and package-manager transition; all 12 Python gate/harness tests pass. Actual API 23 and API 35 must rerun on the new exact snapshot.

## API 23 runtime compatibility regression discovered (02:10 UTC+08)

- [Android verification 51636588109](https://github.com/rendonglugit/svga-next/actions/runs/51636588109) passed on `0a2e458`; downloaded original CI report again confirms 208/208 JVM/Robolectric cases and 173 audited sources.
- [Device smoke 51636588187](https://github.com/rendonglugit/svga-next/actions/runs/51636588187) reached actual instrumented execution on both systems. API 35: 3/3 pass; API 23: 2/3 pass, with one **real runtime compatibility failure** in `actualAttachedViewsRebindAndReleaseIndependently`. The original XML records `NoSuchMethodError: java.util.LinkedHashMap.putIfAbsent` at `ByteSizedCache.becameIdle` when the attached View releases a lease. This is not a launcher or flaky infrastructure error.
- The pure JVM cache now uses an explicit key-presence check and insertion under the existing cache monitor instead of the API 24 map default method. This preserves atomicity and the original idle timestamp; no minSdk increase, test skip, or consumer desugaring requirement. A compiled-bytecode regression rejects known post-23 map default method symbols from the cache class. A source scan for related map/stream/time/atomic API usage found no other direct match in the relevant source beyond unrelated Kotlin Result calls. The existing Android API 23 test remains unchanged and must pass in a fresh run.

## Final automated recheck (02:40 UTC+08)

- [Android verification 51641354509](https://github.com/rendonglugit/svga-next/actions/runs/51641354509) passed on exact source `0a9a13c5478d9516a225e515093d65b24ea850c6`. Original report artifact 17791101552 confirms **209/209** JVM/Robolectric tests (core 34, player 89, runtime 45, compat 17, sample 24), zero failures/ignored. All 173 source files audited; generated docs check, release-gate tests and assembly succeeded.
- [Device smoke 51641354447](https://github.com/rendonglugit/svga-next/actions/runs/51641354447): API 23 **3/3**, API 35 **3/3**, zero failures/errors/skips. The unchanged attached-View rebinding/lease-release test that previously failed on API 23 now passes. Both original JUnit XML files (artifacts 17789598951 and 17790283515) were downloaded, checked against the workflow artifact digests, and independently validated with `tools/device_smoke_report.py`. Both report the expected SDK API and identical source fingerprint `4b267bbe536703a4f5c14593ea6c3621638b4d27dc2095e0f5bab9ae9da1347d`.
- APK SHA-256 (app / instrumentation): API 23 `3ac55980ef03d171275de2715ab21e977cbd8502dfa4dd5963243dbdb40dfbbe` / `15afe9f227d7c3de38bfb763afc3877f10d26a7f2f410d3765b2e39b9457e4ed`; API 35 `96498dac10722391b8340249b7975509ab20c0d41df10e35506416ce59cc6602` / `cb1330f557b8b678976666a9d6bc16fdd4c0280b13daef63be677aeb87664e00`. These are emulator-job APKs, not physical-device candidate evidence.
- [Pages 51641354545](https://github.com/rendonglugit/svga-next/actions/runs/51641354545) succeeded on the same code snapshot. This documentation-only follow-up records that exact tested source, not a claim of new physical-device results.

## Remaining acceptance

- API 23/35 emulator smoke is complete for the above source. Physical-device acceptance remains unperformed and blocks a formal release.
- On two authorized physical Android devices, run instrumented tests and the complete rendering/dynamic/ownership/audio/stress/quality/memory matrix with exact candidate source.
- Update the release evidence after review and actual measurements. Missing hardware evidence is a release blocker, not an asserted pass.
- Historical 0.1.3 device metrics and Maven 0.1.4 source remain distinct from the source-only stability fixes. No re-upload or moving an existing tag.

## Expanded emulator acceptance requested (09:23 UTC+08)

The next emulator pass adds real Demo journeys, without substituting emulator results for physical-device evidence. The previous 209 JVM and six emulator case results remain pinned to their original source. New journey results are pending until both Android CI jobs execute and the original JUnit XML is validated.

- Workbench eight navigation cards, English/Chinese switching, persistence through recreation and actual Runtime Lab navigation.
- Runtime Lab six-way cold/warm load counts, prefetch hit, queued promotion, all three sampling estimates, eligible first CPU draw, viewport release/return, interruption and cache cleanup.
- Dynamic gift template, long multilingual nickname, layer toggle, two independently configured Drawables sharing an entity, return and recreation.
- Legacy frame extraction and SafeClear while two Views retain ownership, then independent unbind/release and reload.
- Normal, fullscreen and small-widget profiling controls with local assets, engine switching and reload.
- 30-second mixed local list stress per engine (Next, official, official+cache): positive successful load count and zero reported load failures.
- Three-engine local benchmark and fresh JSON report, same ORIGINAL repeat-decode policy, all engines complete.

The emulator harness requires all ten named cases (three original stability tests and seven Demo journeys) exactly once, with no failed, errored or skipped test. Timing, audio output, vendor GPU behaviour, long-duration memory health and device visual equivalence remain unverified. The formal physical release gate and the 0.1.4 Maven marker are unchanged.

### First expanded run: three actionable findings (09:40 UTC+08)

[Android verification 51701657921](https://github.com/rendonglugit/svga-next/actions/runs/51701657921) passed on `be0fe15` (artifact 17814453874: 209 JVM/Robolectric cases, zero failures/ignored; audit 174). The [expanded emulator run 51701657954](https://github.com/rendonglugit/svga-next/actions/runs/51701657954) was **not** accepted. Original artifact digests matched the GitHub metadata:

- API 23 (17814808820): 8/10 passed. The three-engine benchmark reported no visible draws for all engines; the compatibility release action reported `isReleased=false`. All three original stability tests passed. The actual mixed-list test completed successfully.
- API 35 (17815651526): 5/7 executed passed; the compat release failed and an actual main-thread `ConcurrentModificationException` occurred in the frozen upstream SoundManager's global volume callback iteration during the official list arm. The instrumentation process ended before the three original smoke cases; they are not counted as passed. The automated benchmark did complete successfully on this image.

Corrections under test:

1. The actual Compat demo now removes the cache owner for the currently displayed source only, in addition to releasing both View owners. It reports remaining ownership truthfully, clears the extracted-frame preview, and checks the actual entity's released state and fresh entity on reload in the release journey.
2. Benchmark playback brings the actual preview into the viewport after layout and before each sampling window; the window is still rejected for missing visible draws or invisible playback Views. This targets the small-display API 23 failure rather than fabricating draw measurements.
3. The Demo initializes and mutes the frozen upstream shared audio manager **once before the first upstream parse**, not during each in-flight load, and no longer clears the global callback map on engine close while async parsing may still be active. Closing each entity still unloads its audio samples. The upstream comparison source is untouched; this removes the harness-induced iteration race, not a claim to repair all upstream internals. Both original 30-second list tests and three-engine benchmark are still required on both Android APIs.

Rerun pending. Neither emulator can certify physical audio output, GPU timing or real-device long-duration behavior.

### Second expanded run: API 23 fully green, raw upstream OOM on API 35 (10:10 UTC+08)

[Android verification 51703975996](https://github.com/rendonglugit/svga-next/actions/runs/51703975996) passed on `3a84017`. Original artifact 17816517580: 209/209 JVM/Robolectric cases, 175 audited sources. [Device smoke 51703976069](https://github.com/rendonglugit/svga-next/actions/runs/51703976069) has mixed results:

- API 23 artifact 17816039970: **10/10**, original XML independently validated; all three previous findings rechecked successfully. Actual 30-second list logs report Next 113 successful loads, official 33, official+cache 983, zero reported load failures. These are load counts in an emulator, not FPS or equal work throughput.
- API 35 artifact 17816965993: 6/7 executed passed (including the benchmark, dynamic/release/profiler/runtime/language cases), and all three original smoke cases were not run after a new **OutOfMemoryError** in the frozen upstream parser during the official no-cache 30-second list arm. The raw logcat reports multiple parser threads and a 192 MiB growth limit with <1% free. Next's 30-second arm completed (330 successful loads, zero recorded failures); this is one observed failure of unrestricted upstream list admission, not a universal reliability or performance result. No upstream source was changed.

The Demo now caps both official list comparator arms at two actual in-flight decodes and 32 queued requests, shared across engine instances. Recycled queued rows are removed immediately. Cancelled running raw decodes keep their slot until actual terminal callbacks; stale successful results are disposed, not installed/cached. Cached hits bypass decode admission; the independent sequential three-engine benchmark is unchanged. The scheduler has three deterministic JVM regression tests covering bounds, cancellation, synchronous/failed completion and thrown start. The real list test still runs three full 30-second arms and requires positive loads, zero reported errors, bounded counters, and drain after leaving. Both official comparator labels and docs disclose the host policy. This safeguards the Demo from the raw unlimited submission pattern without claiming equivalent scheduling or patching the official parser. Rerun pending.
