import hashlib
import os
import subprocess
import tempfile
import unittest
from pathlib import Path
from xml.etree import ElementTree as ET

from device_smoke_report import SMOKE_CLASS, SMOKE_TESTS, DEMO_CLASS, DEMO_TESTS, validate_smoke_reports
from release_gate import (CHECKS, EXCEPTION_MODE, PARTIAL_CHECKS, SNAPSHOT_SOURCE, SNAPSHOT_RUNTIME,
                          SNAPSHOT_APP, SNAPSHOT_TEST, validate, runtime_equivalence_digest)
from unittest.mock import patch

SOURCE = "a" * 64
APP_APK = "b" * 64
TEST_APK = "c" * 64


def smoke_xml(host, omitted=None, failure=None):
    root = ET.Element("testsuite", hostname=host)
    for name in sorted(SMOKE_TESTS):
        if name == omitted:
            continue
        case = ET.SubElement(root, "testcase", classname=SMOKE_CLASS, name=name)
        if name == failure:
            ET.SubElement(case, "failure").text = "synthetic test failure"
    root.set("tests", str(len(root)))
    root.set("failures", "1" if failure else "0")
    root.set("errors", "0")
    root.set("skipped", "0")
    return ET.tostring(root)


class GateTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        subprocess.run(["git", "init", "-q"], cwd=self.root, check=True)
        self.folder = self.root / "docs" / "release-evidence"
        self.folder.mkdir(parents=True)

    def tearDown(self):
        self.temp.cleanup()

    def reference(self, name, content, track=True):
        path = self.folder / name
        content = content.encode() if isinstance(content, str) else content
        path.write_bytes(content)
        relative = path.relative_to(self.root).as_posix()
        if track:
            subprocess.run(["git", "add", "--", relative], cwd=self.root, check=True)
        return {"path": relative, "sha256": hashlib.sha256(content).hexdigest()}

    def evidence(self):
        return {"version": "0.1.5", "source_sha256": SOURCE, "unresolved_findings": [],
                "review_report": self.reference("review.txt", "synthetic review"),
                "app_apk_sha256": APP_APK, "test_apk_sha256": TEST_APK,
                "physical_devices": [
                    {"physical": True, "model": model, "api": api,
                     "source_sha256": SOURCE, "app_apk_sha256": APP_APK, "test_apk_sha256": TEST_APK,
                     "report": self.reference(f"{model}.txt", f"synthetic report {model}"),
                     "instrumentation_xml": self.reference(f"{model}.xml", smoke_xml(model)),
                     "instrumentation_passed": True, "checks": {name: "pass" for name in CHECKS}}
                    for model, api in [("test-low", 29), ("test-high", 35)]
                ]}

    def check(self, data, version="0.1.5", fingerprint=SOURCE):
        validate(data, version, fingerprint, root=self.root)

    def test_valid_schema(self):
        self.check(self.evidence())

    def test_mismatch_and_unresolved_rejected(self):
        for version, fingerprint in [("0.1.6", SOURCE), ("0.1.5", "d" * 64)]:
            with self.assertRaises(ValueError):
                self.check(self.evidence(), version, fingerprint)
        data = self.evidence()
        data["unresolved_findings"] = ["P0"]
        with self.assertRaises(ValueError):
            self.check(data)

    def test_no_emulator_only_or_unverified_device(self):
        for mutation in [{"physical": False}, {"checks": {}}, {"instrumentation_passed": False}, {"api": 35},
                         {"source_sha256": "d" * 64}, {"test_apk_sha256": "d" * 64}, {"app_apk_sha256": "d" * 64}]:
            data = self.evidence()
            data["physical_devices"][0].update(mutation)
            with self.assertRaises(ValueError):
                self.check(data)

    def test_reject_untracked_forged_missing_and_modified_evidence(self):
        data = self.evidence()
        with self.assertRaises(ValueError):
            self.check(dict(data, review_report="nonempty but no evidence"))
        for reference in (
                self.reference("untracked.txt", "untracked", track=False),
                {"path": "docs/release-evidence/absent.txt", "sha256": SOURCE},
                dict(data["review_report"], sha256="d" * 64)):
            with self.assertRaises(ValueError):
                self.check(dict(data, review_report=reference))
        (self.root / data["review_report"]["path"]).write_text("changed after attestation")
        with self.assertRaises(ValueError):
            self.check(data)

    def test_reject_traversal_symlinks_and_reused_reports(self):
        data = self.evidence()
        for path in ("../review.txt", "docs/release-evidence/../review.txt",
                     "/docs/release-evidence/review.txt", "docs/release-evidence//review.txt",
                     "docs/release-evidence\\review.txt"):
            with self.assertRaises(ValueError):
                self.check(dict(data, review_report=dict(data["review_report"], path=path)))
        link = self.folder / "link.txt"
        link.symlink_to("review.txt")
        subprocess.run(["git", "add", "--", str(link.relative_to(self.root))], cwd=self.root, check=True)
        with self.assertRaises(ValueError):
            self.check(dict(data, review_report=dict(data["review_report"], path=str(link.relative_to(self.root)))))
        dirlink = self.folder / "dirlink"
        dirlink.symlink_to(self.folder, target_is_directory=True)
        with self.assertRaises(ValueError):
            self.check(dict(data, review_report=dict(data["review_report"], path="docs/release-evidence/dirlink/review.txt")))
        data["physical_devices"][1]["instrumentation_xml"] = data["physical_devices"][0]["instrumentation_xml"]
        with self.assertRaises(ValueError):
            self.check(data)

    def test_reject_missing_or_failed_instrumentation_even_if_attested(self):
        for kw in ({"omitted": min(SMOKE_TESTS)}, {"failure": min(SMOKE_TESTS)}):
            data = self.evidence()
            data["physical_devices"][0]["instrumentation_xml"] = self.reference("bad.xml", smoke_xml("bad", **kw))
            with self.assertRaises(ValueError):
                self.check(data)

    def exception_evidence(self):
        data = self.evidence()
        data.update(acceptance_mode=EXCEPTION_MODE, snapshot_source_sha256=SNAPSHOT_SOURCE,
                    runtime_equivalence_sha256=SNAPSHOT_RUNTIME,
                    partial_checks_accepted=sorted(PARTIAL_CHECKS),
                    app_apk_sha256=SNAPSHOT_APP, test_apk_sha256=SNAPSHOT_TEST)
        for dev, model, api in zip(data["physical_devices"], ("M2006C3MG", "Pixel 8"), (29, 37)):
            root = ET.fromstring(smoke_xml(model))
            for name in sorted(DEMO_TESTS):
                ET.SubElement(root, "testcase", classname=DEMO_CLASS, name=name)
            root.set("tests", str(len(root)))
            dev.update(model=model, api=api, source_sha256=SNAPSHOT_SOURCE,
                       app_apk_sha256=SNAPSHOT_APP, test_apk_sha256=SNAPSHOT_TEST,
                       instrumentation_xml=self.reference(f"{model}.xml", ET.tostring(root)),
                       checks={name: "partial" if name in PARTIAL_CHECKS else "pass" for name in CHECKS})
        return data

    def test_015_exception_does_not_supply_final_apk_or_full_manual_pass(self):
        with patch("release_gate.runtime_equivalence_digest", return_value=SNAPSHOT_RUNTIME):
            self.check(self.exception_evidence())
            for field, value in (("partial_checks_accepted", []), ("snapshot_source_sha256", SOURCE),
                                 ("app_apk_sha256", APP_APK), ("runtime_equivalence_sha256", SOURCE)):
                data = self.exception_evidence()
                data[field] = value
                with self.assertRaises(ValueError):
                    self.check(data)
            data = self.exception_evidence()
            data["version"] = "0.1.6"
            with self.assertRaises(ValueError):
                self.check(data, "0.1.6")
            data = self.exception_evidence()
            data["physical_devices"][0]["checks"]["audio_lifecycle"] = "pass"
            with self.assertRaises(ValueError):
                self.check(data)
            data = self.exception_evidence()
            data["physical_devices"][0]["instrumentation_xml"] = self.reference("short.xml", smoke_xml("short"))
            with self.assertRaises(ValueError):
                self.check(data)
            data = self.exception_evidence()
            data["acceptance_mode"] = "versioned_physical"
            with self.assertRaises(ValueError):
                self.check(data)
        with patch("release_gate.runtime_equivalence_digest", return_value=SOURCE):
            with self.assertRaises(ValueError):
                self.check(self.exception_evidence())

    def test_runtime_projection_only_normalizes_version_not_runtime_edits(self):
        gradle = self.root / "build.gradle.kts"
        gradle.write_text('allprojects {\n    version = "0.1.5-SNAPSHOT"\n}\n')
        runtime = self.root / "svga-player" / "sample.kt"
        runtime.parent.mkdir()
        runtime.write_text("class A")
        subprocess.run(["git", "add", "build.gradle.kts", "svga-player/sample.kt"], cwd=self.root, check=True)
        before = runtime_equivalence_digest(self.root)
        gradle.write_text(gradle.read_text().replace("0.1.5-SNAPSHOT", "0.1.5"))
        self.assertEqual(before, runtime_equivalence_digest(self.root))
        runtime.write_text("class B")
        self.assertNotEqual(before, runtime_equivalence_digest(self.root))

    def test_observed_xml_counts_and_statuses(self):
        ref = self.reference("smoke.xml", smoke_xml("device"))
        path = self.root / ref["path"]
        self.assertEqual(3, validate_smoke_reports([path]))
        for bad in (b"<testsuite/>",
                    smoke_xml("device").replace(b'tests="3"', b'tests="0"'),
                    smoke_xml("device").replace(b'skipped="0"', b'skipped="1"'),
                    smoke_xml("device").replace(b"<testcase ", b'<testcase status="ignored" ', 1)):
            path.write_bytes(bad)
            with self.assertRaises(ValueError):
                validate_smoke_reports([path])
        path.write_bytes(smoke_xml("device"))
        with self.assertRaises(ValueError):
            validate_smoke_reports([path, path])

    def test_expanded_demo_report_requires_all_cases(self):
        file = self.root / "demo.xml"
        root = ET.fromstring(smoke_xml("synthetic"))
        file.write_bytes(ET.tostring(root))
        with self.assertRaises(ValueError):
            validate_smoke_reports([file], require_demo=True)
        for name in sorted(DEMO_TESTS):
            ET.SubElement(root, "testcase", classname=DEMO_CLASS, name=name)
        root.set("tests", str(len(root)))
        file.write_bytes(ET.tostring(root))
        self.assertEqual(len(SMOKE_TESTS) + len(DEMO_TESTS), validate_smoke_reports([file], require_demo=True))
        root[-1].set("status", "skipped")
        file.write_bytes(ET.tostring(root))
        with self.assertRaises(ValueError):
            validate_smoke_reports([file], require_demo=True)


class EmulatorHarnessTest(unittest.TestCase):
    """SDK path and failure handling regressions, with no actual emulator attached."""

    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        self.sdk = self.root / "sdk with spaces"
        self.script = Path(__file__).with_name("run_device_smoke.sh").resolve()
        self.emulator = self.sdk / "emulator/emulator"
        self.adb = self.sdk / "platform-tools/adb"
        self.write_exec(self.emulator, """#!/bin/bash
printf '%s\n' "$*" > emulator-args.txt
if [[ "${MOCK_EXIT:-0}" = 1 ]]; then exit 42; fi
exec sleep 120
""")
        self.write_exec(self.adb, """#!/bin/bash
set -e
[[ "$1 $2" = "-s emulator-5554" ]]
shift 2
printf '%s\n' "$*" >> adb-calls.txt
case "$*" in
  "shell getprop sys.boot_completed") echo "${MOCK_BOOT:-1}";;
  "shell getprop vold.decrypt")
    if [[ "${MOCK_ENCRYPTION:-0}" = 1 && ! -f decrypt-observed ]]; then
      touch decrypt-observed
      echo trigger_restart_min_framework
    else
      echo trigger_restart_framework
    fi;;
  "shell pm path com.android.settings")
    if [[ "${MOCK_PM_DELAY:-0}" = 1 && ! -f pm-observed ]]; then
      touch pm-observed
      echo "Error: package manager is not yet ready"
    else
      echo package:/system/priv-app/Settings/Settings.apk
    fi;;
  "shell getprop ro.build.version.sdk") echo "${MOCK_API:-35}";;
esac
""")
        for path in ["sample/build/outputs/apk/debug/sample.apk",
                     "sample/build/outputs/apk/androidTest/debug/test.apk"]:
            file = self.root / path
            file.parent.mkdir(parents=True, exist_ok=True)
            file.write_bytes(b"synthetic APK")
        (self.root / "tools").mkdir()
        (self.root / "tools/release_gate.py").write_text("print('synthetic fingerprint')\n")
        (self.root / "tools/device_smoke_report.py").write_text("print('synthetic validator invocation')\n")
        self.write_exec(self.root / "gradlew", """#!/bin/bash
set -e
[[ "$ANDROID_SERIAL" = "emulator-5554" ]]
[[ "$*" = ":sample:connectedDebugAndroidTest" ]]
touch gradle-called
exit "${MOCK_GRADLE_EXIT:-0}"
""")

    def tearDown(self):
        self.temp.cleanup()

    @staticmethod
    def write_exec(path, content):
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content)
        path.chmod(0o755)

    def run_harness(self, **overrides):
        env = dict(os.environ, ANDROID_HOME=str(self.sdk), EXPECTED_API="35", **overrides)
        return subprocess.run(["bash", str(self.script)], cwd=self.root, env=env,
                              text=True, capture_output=True, timeout=20)

    def test_sdk_executables_need_not_be_on_path(self):
        result = self.run_harness()
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn("-port 5554", (self.root / "emulator-args.txt").read_text())
        self.assertTrue((self.root / "gradle-called").exists())
        self.assertIn("emu kill", (self.root / "adb-calls.txt").read_text())
        self.assertIn("synthetic validator invocation", (self.root / "device-smoke/validation.txt").read_text())

    def test_missing_sdk_emulator_fails_before_adb(self):
        self.emulator.unlink()
        result = self.run_harness()
        self.assertNotEqual(0, result.returncode)
        self.assertIn("Required SDK executable not found", result.stderr)
        self.assertFalse((self.root / "adb-calls.txt").exists())

    def test_early_emulator_exit_fails_and_cleans_up(self):
        result = self.run_harness(MOCK_EXIT="1", MOCK_BOOT="0")
        self.assertNotEqual(0, result.returncode)
        self.assertIn("Emulator exited before completing boot", result.stderr)
        self.assertFalse((self.root / "gradle-called").exists())

    def test_minimal_encryption_boot_and_unready_pm_are_not_accepted(self):
        result = self.run_harness(MOCK_ENCRYPTION="1", MOCK_PM_DELAY="1")
        self.assertEqual(0, result.returncode, result.stderr)
        calls = (self.root / "adb-calls.txt").read_text()
        self.assertEqual(4, calls.count("shell getprop vold.decrypt"))
        self.assertEqual(3, calls.count("shell pm path com.android.settings"))
        self.assertTrue((self.root / "gradle-called").exists())
        self.assertIn("Full Android framework is ready", (self.root / "device-smoke/framework-ready.txt").read_text())

    def test_wrong_api_and_gradle_failure_do_not_validate(self):
        result = self.run_harness(MOCK_API="23")
        self.assertNotEqual(0, result.returncode)
        self.assertFalse((self.root / "gradle-called").exists())
        result = self.run_harness(MOCK_GRADLE_EXIT="17")
        self.assertEqual(17, result.returncode)
        self.assertFalse((self.root / "device-smoke/validation.txt").exists())


if __name__ == "__main__":
    unittest.main()
