# Android Weekly submission notes

The repository link was submitted via Android Weekly's [homepage](https://androidweekly.net/) on December 25, 2026. The form confirmed receipt; editorial selection is pending. The proposed description below is a draft, not a claim of acceptance.

## Suggested entry

**Title:** SVGA-Next — A resource-safe SVGA runtime for Android

**Link:** https://github.com/rendonglugit/svga-next

**Description:** An independently maintained, Apache-2.0 Android SVGA runtime based on the original SVGAPlayer-Android renderer. It adds reference-counted asset ownership, byte-budgeted caching, request coalescing, lifecycle-aware views and a legacy compatibility layer. Designed for repeated gift animations and recycled Views, with a bilingual sample, an observable runtime lab, and a three-engine benchmark against pinned upstream code both with and without an entity cache. The strongest result is repeat-load reuse and safe ownership, not universal GPU acceleration.

**Optional article angle:** What changed when we shared decoded gift animations across a RecyclerView: separating cache wins, rendering costs and resource ownership.

## Submission and follow-up checklist

- [x] Public repository with upstream attribution and license, English quickstart, reproducible source/benchmark instructions.
- [x] Maven Central 0.1.5 verified; P1/P2 and stability improvements are included.
- [x] Pre-release physical device tests on API 29, 35 and 37, with [raw Pixel 8 data](release-evidence/2026-12-25/pixel8-api37-benchmark.json) and [reports](STABILITY-2026-12-25.md).
- [ ] Capture an English Demo screenshot/video and later gather final-version physical / reverse-order complex-asset controls.
- [ ] Confirm business asset and matte/dynamic pixel parity, audio cues, and true frame pacing (Perfetto FrameTimeline / FrameTimingMetric) before quoting fresh performance results. Report sample size, release build, device, SHA, P95/P99, and peak/stabilized memory separately.
- [x] 0.1.5 published, final JVM and emulator tests passed, 0.1.5-only physical snapshot exception documented. GitHub release tag/attachments pending authorization; use the verified CI build in the interim.
- [x] Submit the repository link via Android Weekly's link suggestion form; receipt confirmed December 25, 2026.
- [ ] Verify editorial selection in a published issue before adding a featured badge; do not submit the same link again. For a future technical write-up, do not claim “zero OOMs”, “GPU faster than official”, or “fully drop-in for every asset”; describe the pre-release Pixel 8 0.068 ms Next vs 0.028 ms official+cache vs 680.93 ms uncached official repeat median, with the original same-asset test conditions; this measures reuse, not rendering speed.

Read [English demo guide](DEMO.md), [architecture](ARCHITECTURE.md), and [P1/P2 boundaries](P1-P2.md).
