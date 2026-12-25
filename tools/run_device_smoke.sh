#!/usr/bin/env bash
# Run the exact prebuilt app/test APKs on one dedicated CI emulator.
set -euo pipefail

mkdir -p device-smoke
sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [[ -z "$sdk" ]]; then
  echo "Android SDK path is not configured" >&2
  exit 1
fi
emulator="$sdk/emulator/emulator"
adb="$sdk/platform-tools/adb"
for binary in "$emulator" "$adb"; do
  if [[ ! -x "$binary" ]]; then
    echo "Required SDK executable not found: $binary" >&2
    exit 1
  fi
done
: "${EXPECTED_API:?EXPECTED_API must identify the emulator image}"
export ANDROID_SERIAL=emulator-5554
adb_device() { timeout 12 "$adb" -s "$ANDROID_SERIAL" "$@"; }
emulator_pid=""

cleanup() {
  local code=$?
  trap - EXIT
  set +e
  if [[ -n "$emulator_pid" ]]; then
    # A missing/offline device must not hang the EXIT trap until job cancellation.
    timeout 15 "$adb" -s "$ANDROID_SERIAL" logcat -d >device-smoke/logcat.txt 2>&1 || true
    timeout 8 "$adb" -s "$ANDROID_SERIAL" emu kill >/dev/null 2>&1 || true
    kill "$emulator_pid" 2>/dev/null || true
    if kill -0 "$emulator_pid" 2>/dev/null; then
      kill -KILL "$emulator_pid" 2>/dev/null || true
    fi
    wait "$emulator_pid" 2>/dev/null || true
  fi
  if (( code != 0 )) && [[ -f device-smoke/emulator.log ]]; then
    echo "Emulator diagnostics (last 80 lines):" >&2
    tail -n 80 device-smoke/emulator.log >&2
  fi
  exit "$code"
}
trap cleanup EXIT

# setup-android does not put the emulator directory on PATH.
"$emulator" -avd svga-smoke -port 5554 -no-window -no-snapshot-load -no-snapshot-save -no-boot-anim -no-audio -gpu swiftshader_indirect >device-smoke/emulator.log 2>&1 &
emulator_pid=$!
deadline=$((SECONDS + 360))
# API 23 may report boot_completed during a minimal framework while vold
# encrypts /data, then restart system_server. A boot flag alone is not enough
# to install APKs. Require two consecutive full-framework observations.
ready_count=0
until (( ready_count >= 2 )); do
  if ! kill -0 "$emulator_pid" 2>/dev/null; then
    echo "Emulator exited before completing boot" >&2
    exit 1
  fi
  if (( SECONDS >= deadline )); then
    echo "Emulator full framework did not become ready within 360 seconds" >&2
    exit 1
  fi
  if boot_completed=$(adb_device shell getprop sys.boot_completed 2>/dev/null | tr -d '\r\n') &&
     decrypt_state=$(adb_device shell getprop vold.decrypt 2>/dev/null | tr -d '\r\n') &&
     [[ "$boot_completed" = "1" ]] &&
     [[ -z "$decrypt_state" || "$decrypt_state" = "trigger_restart_framework" ]] &&
     settings_path=$(adb_device shell pm path com.android.settings 2>/dev/null | tr -d '\r\n') &&
     [[ "$settings_path" = package:* ]]; then
    ready_count=$((ready_count + 1))
  else
    ready_count=0
  fi
  (( ready_count >= 2 )) || sleep 3
done
printf 'Full Android framework is ready (boot completed, encryption state: %s, package manager responsive).\n' "${decrypt_state:-not required}" | tee device-smoke/framework-ready.txt
adb_device shell input keyevent 82
actual_api=$(adb_device shell getprop ro.build.version.sdk | tr -d '\r\n')
printf 'Expected API %s; actual API %s\n' "$EXPECTED_API" "$actual_api" | tee device-smoke/device-api.txt
test "$actual_api" = "$EXPECTED_API"
sha256sum sample/build/outputs/apk/debug/*.apk sample/build/outputs/apk/androidTest/debug/*.apk >device-smoke/apk-sha256.txt
python3 tools/release_gate.py --fingerprint >device-smoke/source-sha256.txt
timeout 900 ./gradlew :sample:connectedDebugAndroidTest
python3 tools/device_smoke_report.py --require-demo sample/build/outputs/androidTest-results/connected | tee device-smoke/validation.txt
