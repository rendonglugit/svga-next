import hashlib
import subprocess
import tempfile
import unittest
from pathlib import Path
from xml.etree import ElementTree as ET

from device_smoke_report import SMOKE_CLASS, SMOKE_TESTS, validate_smoke_reports
from release_gate import CHECKS, validate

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

if __name__ == "__main__":
    unittest.main()
