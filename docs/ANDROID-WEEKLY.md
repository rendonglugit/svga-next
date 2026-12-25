# Android Weekly submission notes

This is a draft for the maintainer to submit, not a submission or a claim of acceptance. Android Weekly accepts link suggestions via its [homepage](https://androidweekly.net/); editorial selection is independent.

## Suggested entry

**Title:** SVGA-Next — A resource-safe SVGA runtime for Android

**Link:** https://github.com/rendonglugit/svga-next

**Description:** An independently maintained, Apache-2.0 Android SVGA runtime based on the original SVGAPlayer-Android renderer. It adds reference-counted asset ownership, byte-budgeted caching, request coalescing, lifecycle-aware views and a legacy compatibility layer. Designed for repeated gift animations and recycled Views, with a bilingual sample, an observable runtime lab, and a three-engine benchmark against pinned upstream code both with and without an entity cache. The strongest result is repeat-load reuse and safe ownership, not universal GPU acceleration.

**Optional article angle:** What changed when we shared decoded gift animations across a RecyclerView: separating cache wins, rendering costs and resource ownership.

## Before submitting

- [x] Public repository with upstream attribution and license, English quickstart, reproducible source/benchmark instructions.
- [x] Maven Central 0.1.4 actually available; P1/P2 and the latest Demo are a separate unpublished 0.1.5 candidate.
- [x] Pre-release physical device tests on API 29, 35 and 37, with [raw Pixel 8 data](release-evidence/2026-12-25/pixel8-api37-benchmark.json) and [reports](STABILITY-2026-12-25.md).
- [ ] Capture an English Demo screenshot/video, repeat the final versioned candidate and reverse-order complex-asset controls.
- [ ] Confirm business asset and matte/dynamic pixel parity, audio cues, and true frame pacing (Perfetto FrameTimeline / FrameTimingMetric) before quoting fresh performance results. Report sample size, release build, device, SHA, P95/P99, and peak/stabilized memory separately.
- [ ] When ready, release a tested non-SNAPSHOT version containing the new APIs, then update documentation and sample binary/link. Do not market unreleased APIs as present in 0.1.4.
- [ ] Submit the repository or a technical write-up via Android Weekly's link suggestion form. Do not claim “zero OOMs”, “GPU faster than official”, or “fully drop-in for every asset”; describe the pre-release Pixel 8 0.068 ms Next vs 0.028 ms official+cache vs 680.93 ms uncached official repeat median, with the original same-asset test conditions; this measures reuse, not rendering speed.

Read [English demo guide](DEMO.md), [architecture](ARCHITECTURE.md), and [P1/P2 boundaries](P1-P2.md).
