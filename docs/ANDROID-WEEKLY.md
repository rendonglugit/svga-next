# Android Weekly submission notes

This is a draft for the maintainer to submit, not a submission or a claim of acceptance. Android Weekly accepts link suggestions via its [homepage](https://androidweekly.net/); editorial selection is independent.

## Suggested entry

**Title:** SVGA-Next — A resource-safe SVGA runtime for Android

**Link:** https://github.com/rendonglugit/svga-next

**Description:** An independently maintained, Apache-2.0 Android SVGA runtime based on the original SVGAPlayer-Android renderer. It adds reference-counted asset ownership, byte-budgeted caching, request coalescing, lifecycle-aware views and a legacy compatibility layer. The sample workbench makes the runtime behavior observable and compares it against pinned upstream code with and without an entity cache.

**Optional article angle:** What changed when we shared decoded gift animations across a RecyclerView: separating cache wins, rendering costs and resource ownership.

## Before submitting

- [x] Public repository with upstream attribution and license, English quickstart, reproducible source/benchmark instructions.
- [x] Maven Central 0.1.4 actually available; P1/P2 and the latest Demo are a separate 0.1.5-SNAPSHOT source build.
- [ ] Install the English profileable Demo on actual Android devices; capture real screenshots/video and repeat three-engine same-asset runs with consistent dimensions and sound setup.
- [ ] Confirm business asset and matte/dynamic pixel parity, audio cues, and true frame pacing (Perfetto FrameTimeline / FrameTimingMetric) before quoting fresh performance results. Report sample size, release build, device, SHA, P95/P99, and peak/stabilized memory separately.
- [ ] When ready, release a tested non-SNAPSHOT version containing the new APIs, then update documentation and sample binary/link. Do not market unreleased APIs as present in 0.1.4.
- [ ] Submit the repository or a technical write-up via Android Weekly's link suggestion form. Do not claim “zero OOMs”, “GPU faster than official”, or “fully drop-in for every asset”; use the observed historical cache hit numbers only with their original 0.1.3 debug context.

Read [English demo guide](DEMO.md), [architecture](ARCHITECTURE.md), and [P1/P2 boundaries](P1-P2.md).
