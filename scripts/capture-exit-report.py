"""Reproduce a BiliClean exit, then ask the signed diagnostic APK for that run's records."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import tempfile
import time

HOST = "tv.danmaku.bili"
RUNNER = "app.biliclean.diagnostics/."
REASONS = {1: "EXIT_SELF", 2: "SIGNALED", 3: "LOW_MEMORY", 4: "CRASH", 5: "CRASH_NATIVE",
           6: "ANR", 10: "USER_REQUESTED", 13: "OTHER", 14: "FREEZER", 16: "PACKAGE_UPDATED"}


class Device:
    def __init__(self, adb, serial):
        self.prefix = [adb, "-s", serial]

    def run(self, *args, timeout=30, optional=False):
        proc = subprocess.run(self.prefix + list(args), stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                              text=True, encoding="utf-8", errors="replace", timeout=timeout)
        if proc.returncode and not optional:
            raise RuntimeError(f"{args[0]} returned {proc.returncode}: {proc.stderr.strip()[:240]}")
        return proc.stdout.strip()

    def clock(self):
        return int(self.run("shell", "date", "+%s%3N"))

    def apk_digest(self, package):
        paths = self.run("shell", "pm", "path", package).splitlines()
        bases = [s[8:] for s in paths if re.fullmatch(r"package:/data/app/[\w/+.=~-]+/base\.apk", s)]
        if len(bases) != 1:
            raise RuntimeError("Cannot identify the installed base APK for " + package)
        value = self.run("shell", "sha256sum", bases[0]).split()[0]
        if not re.fullmatch(r"[0-9a-f]{64}", value):
            raise RuntimeError("Cannot verify the installed APK for " + package)
        return value

    def snapshot(self):
        pid = self.run("shell", "pidof", "-s", HOST, optional=True)
        windows = self.run("shell", "dumpsys", "window")
        focus = next((line for line in windows.splitlines() if "mCurrentFocus=" in line), "")
        target = re.search(r"u\d+\s+tv\.danmaku\.bili/([\w.$]+)", focus)
        sessions = self.run("shell", "dumpsys", "media_session")
        owned = False
        states = []
        for line in sessions.splitlines():
            package = re.match(r"\s*package=(\S+)", line)
            if package:
                owned = package[1] == HOST
            state = re.search(r"state=PlaybackState\s*\{state=([^,]+), position=(-?\d+)", line)
            if owned and state:
                states.append({"state": state[1], "positionMs": int(state[2])})
        return {"pid": int(pid) if pid.isdigit() else None,
                "foregroundComponent": target[1] if target else None, "media": states}


def log_events(dev, pids, start, end):
    events = []
    for pid in sorted(pids):
        lines = dev.run("shell", "logcat", "-b", "main", "-b", "crash", "-d", f"--pid={pid}",
                        "-v", "epoch", "libc:F", "AndroidRuntime:E", "linker:E", "*:S").splitlines()
        for line in lines:
            epoch = re.match(r"\s*(\d+\.\d+)\s", line)
            if not epoch:
                continue
            ms = round(float(epoch[1]) * 1000)
            if not start <= ms <= end:
                continue
            if "pthread_mutex_lock called on a destroyed mutex" in line:
                message = "FORTIFY: pthread_mutex_lock called on a destroyed mutex"
            elif signal := re.search(r"Fatal signal (\d+) \((\w+)\)", line):
                message = f"Fatal signal {signal[1]} ({signal[2]})"
            elif error := re.search(r"(?:AndroidRuntime\s*:\s*(?:Caused by: )?)([\w.$]+(?:Exception|Error))\b", line):
                message = error[1]
            elif "FATAL EXCEPTION:" in line:
                message = "FATAL EXCEPTION (Java)"
            else:
                continue
            events.append({"timestampMs": ms, "pid": pid, "message": message})
    return sorted(events, key=lambda item: item["timestampMs"])


def crash_buffer_frames(dev, pids, start, end):
    # Android's crash dumper logs under its own PID. Match the tombstone header to
    # the playback PID before retaining module names from its backtrace.
    lines = dev.run("shell", "logcat", "-b", "crash", "-d", "-v", "epoch", "DEBUG:V", "*:S")
    selected = {}
    traces = []
    for line in lines.splitlines():
        match = re.match(r"\s*(\d+\.\d+)\s+(\d+)\s+\d+\s+\w\s+DEBUG\s*:\s*(.*)", line)
        if not match or not start <= round(float(match[1]) * 1000) <= end:
            continue
        logger, message = match[2], match[3]
        if message.startswith("*** ***"):
            selected.pop(logger, None)
        header = re.search(r"\bpid:\s*(\d+),\s*tid:\s*(\d+),.*>>>\s*([^<]+?)\s*<<<", message)
        if header:
            selected.pop(logger, None)
            if int(header[1]) in pids and header[3] == HOST:
                trace = {"pid": int(header[1]), "tid": int(header[2]), "frames": []}
                selected[logger] = trace
                traces.append(trace)
        elif logger in selected:
            frame = re.match(r"\s*#(\d+)\s+pc\s+[0-9a-fA-F]+\s+(\S+)", message)
            if frame:
                module = frame[2].rsplit("/", 1)[-1]
                selected[logger]["frames"].append({"index": int(frame[1]), "module": module})
    return traces


def collect(dev, pids, start, end, folder):
    args = ["shell", "am", "instrument", "-w", "-r", "-e", "fromMs", str(start),
            "-e", "untilMs", str(end), "-e", "pids", ",".join(map(str, sorted(pids))), RUNNER + "ExitReport"]
    # The system may insert a tombstone after the process disappears. Requery the same window once.
    by_exit = {}
    for attempt in range(2):
        output = dev.run(*args, timeout=40)
        match = re.search(r"(?m)^INSTRUMENTATION_RESULT: report=(\{.*\})\s*$", output)
        if not match or "INSTRUMENTATION_CODE: -1" not in output:
            raise RuntimeError("ExitReport failed: " + output[-500:])
        history = json.loads(match[1])
        if history["package"] != HOST or history["fromMs"] != start or history["untilMs"] != end:
            raise ValueError("Collector returned a different query window or package")
        for row in history["exits"]:
            if row["pid"] not in pids or not start <= row["timestampMs"] <= end:
                raise ValueError("Collector returned an unrelated exit")
            key = row["pid"], row["timestampMs"]
            if key not in by_exit or row["trace"]["state"] == "saved" or by_exit[key]["trace"]["state"] != "saved":
                by_exit[key] = row
        history["exits"] = sorted(by_exit.values(), key=lambda item: item["timestampMs"])
        found = {row["pid"] for row in by_exit.values()}
        missing_trace = any(row["reasonCode"] in (2, 5, 6) and row["trace"]["state"] == "not_provided"
                            for row in history["exits"])
        if (pids <= found and not missing_trace) or attempt:
            break
        time.sleep(5)
    history["queryAttempts"] = attempt + 1
    for row in history["exits"]:
        row["reason"] = REASONS.get(row["reasonCode"], str(row["reasonCode"]))
        trace = row["trace"]
        if trace["state"] != "saved":
            continue
        name = f"exit-{row['pid']}-{row['timestampMs']}.trace"
        remote = trace.pop("path")
        if not re.fullmatch(r"/storage/emulated/\d+/Android/data/tv\.danmaku\.bili/files/biliclean-diagnostics/"
                            + re.escape(name), remote):
            raise ValueError("Unexpected diagnostic file location")
        local = folder / name
        with tempfile.NamedTemporaryFile(dir=folder, suffix=".part", delete=False) as staged:
            partial = Path(staged.name)
        try:
            dev.run("pull", remote, str(partial), timeout=90)
            with partial.open("rb") as f:
                actual = hashlib.file_digest(f, "sha256").hexdigest()
            if actual != trace["sha256"] or partial.stat().st_size != trace["bytes"]:
                raise ValueError("Copied trace does not match the device")
            partial.replace(local)
        finally:
            partial.unlink(missing_ok=True)
        trace["localFile"] = name
        dev.run("shell", "rm", "-f", remote)
    return history


def reproduce(dev, args, report):
    if args.mode == "milestones":
        raw = dev.run("shell", "am", "instrument", "-w", "-r", "-e", "video", args.video,
                      "-e", "seconds", str(args.seconds), RUNNER + "PlaybackBreadcrumbs",
                      timeout=args.seconds + 60)
        marks = []
        for ms, pid, phase, component in re.findall(
                r"(?m)^INSTRUMENTATION_STATUS: milestone=(\d+) (\d+) (\w+) *([\w.$]*)\s*$", raw):
            marks.append({"timestampMs": int(ms), "pid": int(pid), "phase": phase, "activity": component})
        report["milestones"] = marks
        report["instrumentationResult"] = [s for s in raw.splitlines() if s.startswith((
            "INSTRUMENTATION_CODE:", "INSTRUMENTATION_RESULT: shortMsg=", "INSTRUMENTATION_RESULT: error=",
            "INSTRUMENTATION_STATUS: summaryWarning="))]
        if not marks:
            raise RuntimeError("No lifecycle milestones received: " + raw[-500:])
        return {item["pid"] for item in marks}
    if args.mode == "home":
        intent = ["-n", HOST + "/tv.danmaku.bili.MainActivityV2"]
    else:
        intent = ["-a", "android.intent.action.VIEW", "-d", "bilibili://video/" + args.video, "-p", HOST]
    launch = dev.run("shell", "am", "start", "-W", "-S", *intent, timeout=60)
    report["launch"] = launch.splitlines()
    if "Error:" in launch or "Exception" in launch:
        raise RuntimeError("Target activity did not launch")
    samples = report["observations"] = []
    t0 = time.monotonic()
    while True:
        sample = dev.snapshot()
        sample["sinceLaunchReturnMs"] = round((time.monotonic() - t0) * 1000)
        samples.append(sample)
        if sample["sinceLaunchReturnMs"] >= args.seconds * 1000:
            break
        time.sleep(min(1.5, max(0, args.seconds - (time.monotonic() - t0))))
    return {sample["pid"] for sample in samples if sample["pid"] is not None}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--mode", choices=["home", "video", "milestones"], default="video")
    parser.add_argument("--video", default="BV1DuZFB8EZi")
    parser.add_argument("--seconds", type=int, default=45)
    parser.add_argument("--output", type=Path, required=True, help="A new directory for this run")
    args = parser.parse_args()
    if not re.fullmatch(r"BV[0-9A-Za-z]{10}", args.video) or not 1 <= args.seconds <= 300:
        parser.error("Invalid video ID or duration")
    dev = Device(args.adb, args.serial)
    if dev.run("get-state") != "device":
        raise RuntimeError("Device unavailable")
    if RUNNER + "ExitReport" not in dev.run("shell", "pm", "list", "instrumentation"):
        raise RuntimeError("Install the BiliClean crash diagnostics APK first")
    args.output.mkdir(parents=True, exist_ok=False)
    report = {"mode": args.mode, "video": args.video if args.mode != "home" else None,
              "model": dev.run("shell", "getprop", "ro.product.model"),
              "api": dev.run("shell", "getprop", "ro.build.version.sdk"), "seconds": args.seconds}
    try:
        report["hostApkSha256"] = dev.apk_digest(HOST)
        report["diagnosticApkSha256"] = dev.apk_digest("app.biliclean.diagnostics")
        report["startMs"] = dev.clock()
        pids = reproduce(dev, args, report)
        report["endMs"] = dev.clock()
        if not pids:
            raise RuntimeError("No target PID observed")
        report["observedPids"] = sorted(pids)
        report["logEvents"] = log_events(dev, pids, report["startMs"], report["endMs"])
        report["crashBufferBacktraces"] = crash_buffer_frames(dev, pids, report["startMs"], report["endMs"])
        if args.mode == "milestones":
            survived = "INSTRUMENTATION_CODE: -1" in report["instrumentationResult"]
        else:
            observations = report["observations"]
            first = next(i for i, row in enumerate(observations) if row["pid"] is not None)
            survived = all(row["pid"] == observations[first]["pid"] for row in observations[first:])
            if args.mode == "video":
                report["foregroundPlayingObserved"] = any(
                    row["foregroundComponent"] and any(s["state"].startswith("PLAYING") for s in row["media"])
                    for row in observations)
        if survived:
            report["outcome"] = "no_process_loss_observed"
        else:
            report["exitHistory"] = collect(dev, pids, report["startMs"], report["endMs"], args.output)
            report["outcome"] = "exit_records_found" if report["exitHistory"]["exits"] else "no_matching_exit_record"
    except Exception as exc:
        report["collectionError"] = str(exc)
        raise
    finally:
        path = args.output / "report.json"
        path.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf8")
        print(path, report.get("outcome", "collection incomplete"), flush=True)


if __name__ == "__main__":
    main()
