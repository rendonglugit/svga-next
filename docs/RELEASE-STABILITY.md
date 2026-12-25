# Stability-first release policy / 稳定性优先发布门禁

**Current formal release: Maven 0.1.4. Current source: 0.1.5 candidate (not published).** A green JVM job, an emulator job, or a single benchmark does not prove an absence of defects; never describe the project as 100% bug-free. A failure, unresolved finding, or unavailable acceptance evidence normally blocks publication. For 0.1.5 only, the maintainer accepted a documented snapshot-equivalence exception, retaining actual historical hashes and explicitly partial matrix checks; all final automated gates and distribution checks still apply. See [the one-version review](release-evidence/2026-12-25/0.1.5-maintainer-review.md). No other version may use that exception. Keep working on main without creating a release tag or changing the Maven release marker until acceptance is complete.

## Independent acceptance layers

| Gate | Evidence required |
|---|---|
| Source | Re-review known renderer, cache, lifecycle, parser and benchmark risks; no unresolved release-blocking findings. |
| JVM | All core/player/runtime/compat/sample tests, build the release AARs, debug and profileable Demo, and test APK. Source-boundary audit and generated documentation check. |
| Android framework | API 23 and 35 emulator execution of the packaged application: real asset parsing, two-owner cache eviction, attached Views, rebind and native Canvas callback clear. This is a functional smoke test, not device-performance evidence. |
| Physical devices | At least two distinct physical models, one API 21–30 and one API 31+. Run the same instrumented tests plus the matrix below on actual candidate bytes. Unmeasured != passed. |
| Distribution | Verify Central publication and compare the four primary staged artifact bytes against Maven Central. Only then create the immutable Git tag and GitHub Release with source-matched APKs and SHA-256 checksums. |

The GitHub release workflow checks the candidate fingerprint, checksums of tracked physical-device evidence and the instrumented test XML, then runs both emulator jobs and all JVM tests before upload. Each emulator job verifies the actual SDK API and parses the XML to require all ten expected cases (three DeviceStabilityTest cases plus seven DemoJourneyTest cases) exactly once, no failures/errors/skips, and nonempty results; it archives the observed API, APK SHA-256 digests and tested-source fingerprint. It does not manufacture a physical-device record; the JSON plus original evidence is an explicit evidence attestation, not automatic proof that manual observations or physical hardware claims occurred. The release marker stays at the last published version in the meantime.

## Physical device matrix (both devices)

1. **Rendering and dynamic content:** local matte, shape, text and replacement examples, exact identical source fixture; compare baseline reference images including transformed/masked edges and independent simultaneous views. Inspect small/mid/original tiers separately.
2. **Reentrant clear/rebind:** interrupt registered callbacks, rapid rebind and Activity finish/recreation; no crash, stale hit regions or residual old layer.
3. **Resource ownership:** 1/6/12 same and different assets, cache eviction while a view remains active, repeated list recycling, navigation, background/foreground, trim memory. No unexpected released-entity use or unbounded live resource growth.
4. **Foreground prefetch and cancellation:** queue blocked speculative work, exact-key foreground promotion and cancellation. Check actual diagnostics and no obsolete delivery.
5. **Audio:** forward/repeat/seek, reverse and static silent, independent active view streams, background/stop/clear, and pool release/reinit. Use owned assets; audio is not verified by a headless no-audio emulator.
6. **List stress:** 30-second profileable stress in three engines, order reversed with identical assets/viewports/quality; official arms use disclosed host admission (2 active/32 queued), not unrestricted upstream scheduling; repeated navigation and at least 10 cycles, inspect logcat for crashes/ANRs and resource cleanup.
7. **Same-quality comparison:** repeated-load ORIGINAL in all arms; separately compare scenario-sampled kernel. Record raw JSON; compare actual image correctness and P95/P99 frame pacing without equating onDraw with GPU presentation. API 31+ use FrameTimeline, earlier APIs record available frame rendering metrics.
8. **Memory recovery:** total/peak/stabilized native, Java and PSS where supported, cache/lease metrics and cleanup. Use comparable controlled, repeatable runs. Do not claim zero leaks or a universal performance gain.

## Device smoke + candidate handoff

```sh
./gradlew :sample:assembleDebug :sample:assembleDebugAndroidTest :sample:assembleBenchmark
# Record exact app/test artifacts used on the authorized dedicated devices.
sha256sum sample/build/outputs/apk/debug/*.apk sample/build/outputs/apk/androidTest/debug/*.apk
ANDROID_SERIAL=TEST_DEVICE ./gradlew :sample:connectedDebugAndroidTest
python3 tools/device_smoke_report.py --require-demo sample/build/outputs/androidTest-results/connected
# After all source is committed/staged, fingerprint the exact candidate:
python3 tools/release_gate.py --fingerprint
```

For the release candidate, set the intended non-SNAPSHOT version (without changing the release marker), then build/test that exact source. Save the actual per-device reports and original instrumented JUnit XML under `docs/release-evidence/` and add them to Git. Use distinct evidence files for each device, and retain raw logs/traces separately as appropriate (remove private identifiers before sharing). Save the actual checksums and results in the tracked root `release-evidence.json` after acceptance. Required fields:

- `version`, matching the candidate project version.
- `source_sha256`, printed by `tools/release_gate.py --fingerprint` for the tested source (includes tracked module sources, fixtures, Gradle inputs and relevant workflows).
- `unresolved_findings`: empty list only after closing every known release-blocking finding.
- `app_apk_sha256` and `test_apk_sha256`: lowercase 64-character SHA-256 digests of the actual candidate app and instrumentation APKs. Use the same exact pair of APKs on both physical devices.
- `review_report`: evidence object with `path` and `sha256`, for the actual follow-up review.
- `physical_devices`: each entry contains `physical: true`, actual `model`, integer `api`, the exact candidate `source_sha256`, `app_apk_sha256`, and `test_apk_sha256`; `report` is an evidence object for the physical-device results/raw trace and log summary; `instrumentation_xml` is an evidence object for that device's original JUnit instrumentation XML. Include `instrumentation_passed: true`, and `checks` with actual `"pass"` results for all eight keys in `tools/release_gate.py`.
- Each evidence object uses a repository-relative `path` strictly below `docs/release-evidence/` and its lowercase SHA-256 in `sha256`. Files must be nonempty tracked regular files; missing/untracked entries, symlinks (including parent directories), traversal, checksum mismatch and reused instrumentation XML are rejected. The XML must contain the three passing smoke tests exactly once with no failed/error/skipped cases.
- Record APK hashes from the actual installed/tested APKs; the gate validates consistency across the two device attestations. It does not rebuild those exact APK bytes or assert that report provenance is cryptographically authenticated. Physical devices and raw manual results still require responsible human verification. CI emulator artifacts are built from the candidate source and archived with their own APK hashes (debug signing or build environment may produce different bytes).

Do not create a placeholder pass record. Any change to the fingerprinted source invalidates the record. Run `python3 tools/release_gate.py --version VERSION` before requesting publication. A non-SNAPSHOT version plus evidence, by itself, does not publish anything. Update the release marker only when the manual evidence and review are complete, or dispatch the publish workflow from main. Maven Central artifacts cannot be silently replaced. If publication succeeds but GitHub release fails, reconcile the immutable exact source/tag/artifact rather than re-uploading or moving an existing tag.

**历史边界：** 0.1.4 已发布且源提交为 df391209；旧 0.1.3 真机数据不代表本轮。旧版本缺少 Tag 不得通过将当前 main 错标为 0.1.4 修复。新发布生成严格对应的 tag、Release 和 APK，不自动重发历史 Maven 坐标。

Public repository note: before committing evidence, redact device serials, account identifiers, internal URLs, confidential material, and other private data. The Android device reports and APK checksums are attached to a candidate only after explicit actual testing. Source fingerprint + report hashes associate the evidence with the source; a separately built APK can have different signing/build metadata and must not be called byte-identical to the physical-device APK unless its hash matches.
