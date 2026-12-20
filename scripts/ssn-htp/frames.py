"""Sample only Bili video/overlay SurfaceViews. Keep unique presentation timestamps.

Run from the repository root while the app is playing, e.g.
python scripts/ssn-htp/frames.py --serial SERIAL --name playback --seconds 45
The device's BiliClean log uses the same clock with adb logcat -v monotonic.
"""
import argparse
import json
import os
from pathlib import Path
import re
import subprocess
import time


def stats(times, start=0, stop=float("inf")):
    ts = sorted(t for t in set(times) if start * 1e9 <= t < stop * 1e9)
    delta = sorted((b-a)/1e6 for a, b in zip(ts, ts[1:]))
    if not delta:
        return None
    return dict(frames=len(ts), duration_s=round((ts[-1]-ts[0])/1e9, 3),
                p50_ms=round(delta[int(len(delta)*.50)], 2),
                p95_ms=round(delta[int(len(delta)*.95)], 2),
                p99_ms=round(delta[int(len(delta)*.99)], 2),
                max_ms=round(delta[-1], 2), over100ms=sum(d > 100 for d in delta))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--name", required=True)
    parser.add_argument("--seconds", type=int, default=45)
    args = parser.parse_args()
    if not re.fullmatch(r"[\w-]+", args.name) or not 1 <= args.seconds <= 600:
        parser.error("Use a simple name and 1–600 seconds")
    adb = [os.environ["ANDROID_HOME"] + "/platform-tools/adb.exe", "-s", args.serial]

    def shell(command):
        return subprocess.check_output(adb+["shell", command], timeout=6).decode("utf8", errors="replace")

    start = time.monotonic()
    frames = {}
    while time.monotonic() - start < args.seconds:
        layers = re.findall(r"\w+ SurfaceView\[tv\.danmaku\.bili/[\w.]+\]\(BLAST\)#\d+",
                            shell("dumpsys SurfaceFlinger --list"))
        for layer in layers:
            records = shell(f"dumpsys SurfaceFlinger --latency '{layer}'").splitlines()
            for row in records:
                if re.fullmatch(r"\s*\d+\s+\d+\s+\d+\s*", row):
                    t = int(row.split()[1])
                    if 0 < t < 2**62:  # exclude pending fences and empty slots
                        frames.setdefault(layer, set()).add(t)
        time.sleep(.8)
    if not frames:
        raise RuntimeError("No Bili playback timestamps reported by SurfaceFlinger")
    dest = Path(__file__).resolve().parents[2] / "local/phone-ssn"
    dest.mkdir(exist_ok=True, parents=True)
    (dest / (args.name + ".json")).write_text(json.dumps({k: sorted(v) for k,v in frames.items()}))
    for layer, values in frames.items():
        print(layer, stats(values))


if __name__ == "__main__":
    main()
