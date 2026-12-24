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

## Remaining acceptance

- Execute the emulator smoke on API 23 and API 35; preserve the exact app/test APK hashes and original results.
- On two authorized physical Android devices, run instrumented tests and the complete rendering/dynamic/ownership/audio/stress/quality/memory matrix with exact candidate source.
- Update the release evidence after review and actual measurements. Missing hardware evidence is a release blocker, not an asserted pass.
- Historical 0.1.3 device metrics and Maven 0.1.4 source remain distinct from the source-only stability fixes. No re-upload or moving an existing tag.
