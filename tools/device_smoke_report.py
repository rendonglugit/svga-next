#!/usr/bin/env python3
"""Verify Android instrumented smoke results rather than trusting only Gradle's exit."""
import argparse
import xml.etree.ElementTree as ET
from pathlib import Path

SMOKE_CLASS = "dev.svganext.sample.DeviceStabilityTest"
SMOKE_TESTS = frozenset((
    "preparedAssetCoalescesAndRetainedLeasesSurviveEviction",
    "actualAttachedViewsRebindAndReleaseIndependently",
    "nativeCanvasCallbackClearAbortsSecondLayerAndRestoresCanvas",
))
DEMO_CLASS = "dev.svganext.sample.DemoJourneyTest"
DEMO_TESTS = frozenset((
    "workbenchLanguageAndNavigation",
    "runtimeLabColdWarmPromotionViewportAndCancellation",
    "dynamicTemplateEditsAndTwoViewIsolation",
    "compatSafeClearAndFrameExtraction",
    "profilerNormalFullscreenAndDownsample",
    "threeEngineListStress",
    "threeEngineBenchmarkProducesFreshReport",
))
MAX_REPORT_BYTES = 16 * 1024 * 1024


def validate_smoke_reports(paths, require_demo=False):
    """Require every smoke case exactly once and no skipped/failed/error cases."""
    required = {(SMOKE_CLASS, name) for name in SMOKE_TESTS}
    if require_demo:
        required.update((DEMO_CLASS, name) for name in DEMO_TESTS)
    passed = set()
    count = 0
    for path in paths:
        if not path.is_file() or not 0 < path.stat().st_size <= MAX_REPORT_BYTES:
            raise ValueError(f"Missing, empty or too large instrumentation XML: {path.name}")
        try:
            root = ET.parse(path).getroot()
        except ET.ParseError as error:
            raise ValueError(f"Invalid instrumentation XML: {path.name}") from error
        if root.tag not in ("testsuites", "testsuite"):
            raise ValueError(f"Unexpected instrumentation XML root: {path.name}")
        testcases = list(root.iter("testcase"))
        if not testcases:
            raise ValueError(f"No instrumentation tests in {path.name}")
        for suite in root.iter():
            if suite.tag not in ("testsuites", "testsuite"):
                continue
            for attr in ("failures", "errors", "skipped", "disabled"):
                if attr in suite.attrib and int(suite.attrib[attr]) != 0:
                    raise ValueError(f"Instrumentation reports nonzero {attr}: {path.name}")
            if "tests" in suite.attrib and int(suite.attrib["tests"]) != len(list(suite.iter("testcase"))):
                raise ValueError(f"Instrumentation test count mismatch: {path.name}")
        for case in testcases:
            count += 1
            if any(element.tag in ("failure", "error", "skipped", "ignored")
                   for element in case.iter()):
                raise ValueError(f"Failed/skipped instrumentation test: {case.get('name')}")
            if case.get("status", "").lower() in ("notrun", "ignored", "skipped", "failed", "error"):
                raise ValueError(f"Instrumentation did not pass: {case.get('name')}")
            key = (case.get("classname"), case.get("name"))
            if key in required:
                if key in passed:
                    raise ValueError(f"Duplicate smoke result: {key}")
                passed.add(key)
    if passed != required:
        missing = ", ".join(f"{cls}.{name}" for cls, name in sorted(required - passed))
        raise ValueError(f"Missing passing smoke tests: {missing}")
    return count


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("path", type=Path, help="JUnit XML or directory of TEST-*.xml")
    parser.add_argument("--require-demo", action="store_true", help="Require all seven actual Demo journeys in addition to core smoke tests")
    args = parser.parse_args()
    paths = sorted(args.path.rglob("TEST-*.xml")) if args.path.is_dir() else [args.path]
    try:
        count = validate_smoke_reports(paths, require_demo=args.require_demo)
    except (ValueError, OSError) as error:
        raise SystemExit(f"Device smoke blocked: {error}") from error
    print(f"Verified {len(SMOKE_TESTS) + (len(DEMO_TESTS) if args.require_demo else 0)} required smoke tests; {count} total passing cases.")


if __name__ == "__main__":
    main()
