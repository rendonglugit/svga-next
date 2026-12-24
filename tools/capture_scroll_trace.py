#!/usr/bin/env python3
"""Capture comparable 30s local RecyclerView runs on a dedicated Android device.

Uses the installed profileable sample (not a production application). No APK
installation or data clearing is performed. Perfetto is evidence, not an FPS result.
"""
import argparse
import pathlib
import subprocess
import time

PACKAGE = "dev.svganext.sample"
ACTIVITY = PACKAGE + "/.ListPerformanceActivity"
ENGINES = ("next", "official", "official-cache")
CONFIG = """buffers { size_kb: 65536 fill_policy: RING_BUFFER }
duration_ms: 45000
data_sources { config { name: "android.surfaceflinger.frametimeline" } }
data_sources {
 config {
  name: "linux.ftrace"
  ftrace_config {
   ftrace_events: "sched/sched_switch"
   ftrace_events: "sched/sched_wakeup"
   atrace_categories: "gfx"
   atrace_categories: "view"
   atrace_apps: "dev.svganext.sample"
  }
 }
}
"""

def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--serial", required=True, help="Explicit dedicated adb device serial")
    p.add_argument("--out", type=pathlib.Path, required=True)
    p.add_argument("--reverse", action="store_true", help="Reverse engine order in the second pass")
    args = p.parse_args()
    args.out.mkdir(parents=True, exist_ok=False)
    adb = ["adb", "-s", args.serial]
    def run(*command, **kwargs):
        return subprocess.run([*adb, *command], check=True, text=True, **kwargs)
    sdk = int(run("shell", "getprop", "ro.build.version.sdk", capture_output=True).stdout.strip())
    if sdk < 31:
        raise SystemExit("FrameTimeline capture requires API 31+")
    if not run("shell", "pm", "path", PACKAGE, capture_output=True).stdout.startswith("package:"):
        raise SystemExit("Install the profileable sample-benchmark.apk first")
    (args.out / "device.txt").write_text(run("shell", "getprop", capture_output=True).stdout)
    (args.out / "package.txt").write_text(run("shell", "dumpsys", "package", PACKAGE, capture_output=True).stdout)
    for engine in reversed(ENGINES) if args.reverse else ENGINES:
        remote = f"/data/local/tmp/svga-scroll-{engine}-{int(time.time())}.perfetto-trace"
        run("shell", "am", "force-stop", PACKAGE)
        # Clear only the target process' runtime state with an app restart.
        # No global logcat clear, pm clear, or production app modification.
        with (args.out / f"{engine}-perfetto.log").open("w") as log:
            capture = subprocess.Popen(
                [*adb, "shell", "perfetto", "--txt", "-c", "-", "-o", remote],
                stdin=subprocess.PIPE, stdout=log, stderr=subprocess.STDOUT, text=True,
            )
            try:
                capture.stdin.write(CONFIG)
                capture.stdin.close()
                time.sleep(2)
                run("shell", "am", "start", "-W", "-n", ACTIVITY,
                    "--es", "benchmark_engine", engine, "--ez", "benchmark_stress", "true")
                pid = run("shell", "pidof", PACKAGE, capture_output=True).stdout.strip()
                if not pid.isdigit():
                    raise RuntimeError("Unable to identify one benchmark sample process")
                capture.wait(timeout=60)
                if capture.returncode:
                    raise RuntimeError(f"Perfetto failed for {engine}; see capture log")
            finally:
                if capture.poll() is None:
                    capture.terminate()
                    capture.wait(timeout=10)
        run("pull", remote, str(args.out / f"{engine}.perfetto-trace"))
        # Scope logcat to the sample's profiler tag and capture time.
        # Device/host zones can differ; use all matching tagged records, require
        # current engine's most recent START and END rather than assuming clock equality.
        logs = run("logcat", "-d", "--pid", pid, "-v", "threadtime", "-s", "SVGA_PROFILER:I", capture_output=True).stdout
        key = f"STRESS_START engine={engine} "
        block = logs[logs.rfind(key):] if key in logs else ""
        (args.out / f"{engine}-profiler.log").write_text(block)
        if f"STRESS_END engine={engine} " not in block:
            raise RuntimeError(f"{engine} did not report completion; trace is not a completed run")
        run("shell", "am", "force-stop", PACKAGE)
        time.sleep(10)
    print(f"Traces captured under {args.out}; inspect FrameTimeline expected/actual deadlines in Perfetto.")

if __name__ == "__main__":
    main()
