#!/usr/bin/env python3
"""Refuse a formal publish until the versioned code has documented physical-device acceptance."""
import argparse
import hashlib
import json
import re
import subprocess
from pathlib import Path
import stat

from device_smoke_report import validate_smoke_reports

ROOT = Path(__file__).resolve().parents[1]
EVIDENCE = ROOT / "release-evidence.json"
MODULES = ("svga-core/", "svga-player/", "svga-runtime/", "svga-compat/", "benchmark-upstream/", "sample/")
CHECKS = ("rendering_and_dynamic_slots", "reentrant_clear_and_rebind", "lease_eviction_and_recycling",
          "foreground_prefetch_and_cancellation", "audio_lifecycle", "list_stress_and_no_crash",
          "same_quality_comparison", "memory_recovery")

def digest():
    # Include every tracked module file (fixtures included), root Gradle inputs
    # and the exact smoke/test workflow. Exclude only mutable prose and release marker.
    tracked = subprocess.check_output(["git", "ls-files", "-z"], cwd=ROOT).split(b"\0")
    included = ("build.gradle.kts", "settings.gradle.kts", "gradle.properties",
                "gradlew", "gradlew.bat", ".github/workflows/android.yml",
                ".github/workflows/device-smoke.yml", ".github/workflows/publish.yml",
                "tools/release_gate.py", "tools/test_release_gate.py",
                "tools/device_smoke_report.py", "tools/run_device_smoke.sh", "tools/audit_sources.py", "tools/sync_docs.py",
                "LICENSE", "NOTICE")
    h = hashlib.sha256()
    for raw in sorted(filter(None, tracked)):
        path = raw.decode("utf-8")
        if path not in included and not path.startswith(MODULES + ("gradle/",)):
            continue
        h.update(raw + b"\0" + hashlib.sha256((ROOT / path).read_bytes()).digest())
    return h.hexdigest()

# Narrow, maintainer-authorized v0.1.5 exception. The immutable historical
# evidence is for the snapshot, not for the final signed distribution.
# No other version or runtime/Gradle change may use this exception.
EXCEPTION_MODE = "maintainer_snapshot_equivalence_0.1.5"
SNAPSHOT_SOURCE = "aec6e120020797a11587e34e3db82e102f04adc90dad31560ecb681eb6b328bc"
SNAPSHOT_RUNTIME = "fe7f595e3d322c2d37fce3d60f43736ead4b253f75a417463f99bdb0e6551674"
SNAPSHOT_APP = "506fa13cd86423fcd196ea249f0b6ec084aa8866bfdd3b65e33618548c9d4db9"
SNAPSHOT_TEST = "605492c37b0826ba03e4b73891369bf1052df4e0683ad272969fbcf869605c06"
PARTIAL_CHECKS = frozenset(("rendering_and_dynamic_slots", "audio_lifecycle", "list_stress_and_no_crash",
                           "same_quality_comparison", "memory_recovery"))


def runtime_equivalence_digest(root):
    """Pin executable source and Gradle inputs; normalize ONLY the version literal."""
    tracked = subprocess.check_output(["git", "ls-files", "-z"], cwd=root).split(b"\0")
    included = ("build.gradle.kts", "settings.gradle.kts", "gradle.properties",
                "gradlew", "gradlew.bat", "LICENSE", "NOTICE")
    h = hashlib.sha256()
    for raw in sorted(filter(None, tracked)):
        path = raw.decode("utf-8")
        if path not in included and not path.startswith(MODULES + ("gradle/",)):
            continue
        content = (root / path).read_bytes()
        if path == "build.gradle.kts":
            content, count = re.subn(rb'(?m)^(\s*version = ")0\.1\.5(?:-SNAPSHOT)?("$)',
                                      rb'\g<1>0.1.5\g<2>', content)
            require(count == 1, "Unexpected version literal for 0.1.5 equivalence")
        h.update(raw + b"\0" + hashlib.sha256(content).digest())
    return h.hexdigest()


def require(condition, message):
    if not condition:
        raise ValueError(message)


def is_sha256(value):
    return isinstance(value, str) and re.fullmatch(r"[0-9a-f]{64}", value) is not None


def tracked_evidence(reference, root, purpose):
    """Resolve only regular, tracked evidence under docs/release-evidence/.

    Verify every path component before reading; Git's index must contain the
    exact ordinary file, not a link, submodule or conflicted entry.
    """
    require(isinstance(reference, dict), f"Missing {purpose} evidence reference")
    relative = reference.get("path")
    expected = reference.get("sha256")
    require(isinstance(relative, str) and is_sha256(expected), f"Invalid {purpose} path or SHA-256")
    parts = relative.split("/")
    require(len(parts) >= 3 and parts[:2] == ["docs", "release-evidence"] and
            all(part not in ("", ".", "..") and "\\" not in part and "\0" not in part for part in parts),
            f"{purpose} path must stay below docs/release-evidence/")
    current = root
    try:
        for index, part in enumerate(parts):
            current /= part
            mode = current.lstat().st_mode
            require(not stat.S_ISLNK(mode), f"Symlink forbidden in {purpose} evidence")
            require(stat.S_ISDIR(mode) if index < len(parts) - 1 else stat.S_ISREG(mode),
                    f"{purpose} is not a regular evidence file")
        # --literal-pathspecs avoids interpreting pathspec metacharacters.
        entries = subprocess.check_output(
            ["git", "--literal-pathspecs", "ls-files", "--stage", "-z", "--", relative],
            cwd=root).split(b"\0")
    except (OSError, subprocess.CalledProcessError) as error:
        raise ValueError(f"Cannot read tracked {purpose} evidence") from error
    real_entries = [entry for entry in entries if entry]
    require(len(real_entries) == 1, f"{purpose} evidence must be tracked exactly once")
    metadata, _, indexed_path = real_entries[0].partition(b"\t")
    fields = metadata.split()
    require(indexed_path == relative.encode("utf-8") and len(fields) == 3 and
            fields[0] in (b"100644", b"100755") and fields[2] == b"0",
            f"{purpose} evidence must be a tracked regular file")
    h = hashlib.sha256()
    bytes_read = 0
    with current.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            bytes_read += len(block)
            h.update(block)
    require(bytes_read > 0, f"Empty {purpose} evidence")
    require(h.hexdigest() == expected, f"{purpose} evidence SHA-256 mismatch")
    return current


def validate(data, expected_version, source_digest, root=ROOT):
    root = Path(root).resolve()
    require(isinstance(data, dict), "Evidence root must be an object")
    require(is_sha256(source_digest), "Invalid candidate source SHA-256")
    require(data.get("version") == expected_version, "Evidence version does not match candidate")
    require(data.get("source_sha256") == source_digest, "Evidence belongs to a different source tree")
    require(data.get("unresolved_findings") == [], "Known findings remain unresolved")
    mode = data.get("acceptance_mode", "versioned_physical")
    require(mode in ("versioned_physical", EXCEPTION_MODE), "Unknown acceptance mode")
    exception = mode == EXCEPTION_MODE
    device_source_digest = source_digest
    if exception:
        require(expected_version == "0.1.5", "Snapshot exception is limited to 0.1.5")
        require(data.get("snapshot_source_sha256") == SNAPSHOT_SOURCE and
                data.get("runtime_equivalence_sha256") == SNAPSHOT_RUNTIME and
                runtime_equivalence_digest(root) == SNAPSHOT_RUNTIME,
                "0.1.5 snapshot runtime equivalence failed")
        require(data.get("app_apk_sha256") == SNAPSHOT_APP and data.get("test_apk_sha256") == SNAPSHOT_TEST,
                "Snapshot exception must retain original tested APK digests")
        require(data.get("partial_checks_accepted") == sorted(PARTIAL_CHECKS),
                "Partial physical checks must be disclosed, not marked passed")
        device_source_digest = SNAPSHOT_SOURCE
    review_path = tracked_evidence(data.get("review_report"), root, "follow-up review")
    require(is_sha256(data.get("app_apk_sha256")) and is_sha256(data.get("test_apk_sha256")),
            "Missing candidate app/test APK SHA-256")
    devices = data.get("physical_devices")
    require(isinstance(devices, list) and len(devices) >= 2, "At least two physical devices are required")
    apis = set()
    models = set()
    reports = set()
    xml_reports = set()
    xml_hashes = set()
    for device in devices:
        require(isinstance(device, dict), "Physical device must be an object")
        require(device.get("physical") is True, "Emulators cannot satisfy physical-device acceptance")
        model, api, report = device.get("model"), device.get("api"), device.get("report")
        require(isinstance(model, str) and bool(model.strip()), "Missing device model")
        require(type(api) is int and api >= 21, "Invalid device API")
        require(device.get("source_sha256") == device_source_digest, f"{model}: tested a different source")
        require(device.get("app_apk_sha256") == data["app_apk_sha256"] and
                device.get("test_apk_sha256") == data["test_apk_sha256"], f"{model}: tested different app/test APKs")
        report_path = tracked_evidence(report, root, f"{model} device report")
        xml_path = tracked_evidence(device.get("instrumentation_xml"), root, f"{model} instrumentation XML")
        xml_sha = device["instrumentation_xml"]["sha256"]
        require(report_path not in reports | xml_reports | {review_path} and
                xml_path not in reports | xml_reports | {review_path, report_path} and
                xml_sha not in xml_hashes,
                "Physical devices must have distinct report and instrumentation evidence")
        reports.add(report_path)
        xml_reports.add(xml_path)
        xml_hashes.add(xml_sha)
        validate_smoke_reports([xml_path], require_demo=exception)
        require(device.get("instrumentation_passed") is True, "Instrumented smoke has not passed")
        checks = device.get("checks")
        require(isinstance(checks, dict), f"{model}: missing checks")
        for check in CHECKS:
            expected = "partial" if exception and check in PARTIAL_CHECKS else "pass"
            require(checks.get(check) == expected, f"{model}: missing documented {check}={expected}")
        apis.add(api)
        models.add(model.strip().casefold())
    if exception:
        require(models == {"pixel 8", "m2006c3mg"} and apis == {29, 37} and len(devices) == 2,
                "0.1.5 exception requires the two full-suite snapshot devices")
    require(len(models) >= 2 and min(apis) <= 30 and max(apis) >= 31,
            "Use two distinct physical models spanning API <=30 and API >=31")

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--fingerprint", action="store_true", help="Print current tracked source fingerprint")
    parser.add_argument("--version", help="Require the release candidate version")
    args = parser.parse_args()
    fingerprint = digest()
    if args.fingerprint:
        print(fingerprint)
        return
    project_version = re.search(r'^\s*version = "([^"]+)"', (ROOT / "build.gradle.kts").read_text(), re.M).group(1)
    version = args.version or project_version
    try:
        require(version == project_version, "Expected version does not match build.gradle.kts")
        if not re.fullmatch(r"\d+\.\d+\.\d+", version):
            raise ValueError("Snapshot is not a formal release candidate")
        if EVIDENCE.is_symlink() or not EVIDENCE.is_file():
            raise ValueError("No regular physical-device acceptance evidence recorded (release-evidence.json)")
        marker = subprocess.check_output(["git", "ls-files", "--stage", "-z", "--", EVIDENCE.name], cwd=ROOT)
        require(re.fullmatch(rb"100(?:644|755) [0-9a-f]+ 0\trelease-evidence\.json\x00", marker) is not None,
                "Acceptance record release-evidence.json must be a tracked regular file")
        data = json.loads(EVIDENCE.read_text())
        validate(data, version, fingerprint)
        if data.get("acceptance_mode") == EXCEPTION_MODE:
            print("Maintainer-authorized 0.1.5 snapshot equivalence; partial physical checks, final APK not physically retested.")
    except (ValueError, TypeError, AttributeError, KeyError, OSError) as error:
        raise SystemExit(f"Release blocked: {error}") from error
    print(f"Release evidence matches {version} / {fingerprint}")

if __name__ == "__main__":
    main()
