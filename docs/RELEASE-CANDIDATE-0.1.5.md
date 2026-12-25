# 0.1.5 candidate acceptance handoff

**Decision recorded 12:21 UTC+08:** the maintainer explicitly chose to publish based on the genuine snapshot evidence and final automated gates, without repeating the final versioned physical-device matrix. See [the one-version exception and remaining partial checks](release-evidence/2026-12-25/0.1.5-maintainer-review.md). The instructions below describe the full physical retest for any later acceptance effort; they are not a claim it already happened.

The three devices passed meaningful pre-release tests on `db22a12`. Their recorded source fingerprint is `aec6e120020797a11587e34e3db82e102f04adc90dad31560ecb681eb6b328bc`. The final candidate changes the project version and documentation generator; **do not relabel the old APK checksums, fingerprint or XML**. Maven 0.1.5 has since been published under the documented maintainer exception. The instructions are preserved for future physical acceptance.

On the physical-device testing computer, pull the current main candidate. Build once and use exactly the same debug app/test APK pair on the Redmi 9C (API 29) and Pixel 8 (API 37). Preserve the actual hashes, SDK, model, and original separate XML files.

```sh
git pull --ff-only
python3 tools/release_gate.py --fingerprint
./gradlew :sample:assembleDebug :sample:assembleDebugAndroidTest :sample:assembleBenchmark
shasum -a 256 sample/build/outputs/apk/debug/*.apk sample/build/outputs/apk/androidTest/debug/*.apk sample/build/outputs/apk/benchmark/*.apk
# Select and authorize each dedicated physical device before each run.
ANDROID_SERIAL=TEST_DEVICE ./gradlew :sample:connectedDebugAndroidTest
python3 tools/device_smoke_report.py --require-demo sample/build/outputs/androidTest-results/connected
# Copy the original XML to a distinct tracked filename before testing the next device.
```

Record the eight checks in [RELEASE-STABILITY.md](RELEASE-STABILITY.md) against this exact candidate, without merely asserting pass. The earlier reports establish useful safety evidence but do not document every matrix item: in particular all audio cue/seek/reverse/silent and independent stream cases, explicit matte/dynamic parity, equal-input reversed three-engine list and true device frame timing, comparable peak/stabilized memory. Capture the missing observations using actual devices; distinguish the official+cache comparator from raw official. Do not infer a passing check from an absent measurement. Keep raw logs/traces locally or attach redacted records.

When both actual device reports, original XML and the follow-up review are ready, create `release-evidence.json` conforming to the existing gate, with actual candidate fingerprint and APK pair. Run `python3 tools/release_gate.py --version 0.1.5`. Only then trigger the Maven publication; verify Central byte equality and immutable tag/Release, then advance the published version in the docs and Maven release marker as appropriate. Do not run publish before actual evidence exists.
