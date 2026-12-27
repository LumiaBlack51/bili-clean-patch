"""Cold-start the public playback fixture on a designated device. Requires Pillow."""
import argparse
import io
import json
import re
import subprocess
import time
from pathlib import Path

PACKAGE = "tv.danmaku.bili"
VIDEO = "BV1DuZFB8EZi"
SAMPLES = (2, 6, 12, 19, 26, 36, 48, 55, 58, 62)


def playing(session):
    for block in re.split(r"(?m)^[ \t]*package=", session)[1:]:
        name, _, state = block.partition("\n")
        if name.strip() == PACKAGE and "state=PlaybackState {state=PLAYING(3)" in state:
            return True
    return False


def validate(rows, markers):
    if [r["seconds"] for r in rows] != list(SAMPLES):
        raise RuntimeError("Incomplete samples")
    if not rows[0]["pid"] or len({r["pid"] for r in rows}) != 1:
        raise RuntimeError("Main process missing or restarted")
    if not all(r["details"] and r["playing"] for r in rows if r["seconds"] >= 19):
        raise RuntimeError("Playback session or detail activity lost")
    if sum(r.get("changed_pct", 0) > 1 for r in rows) < 2:
        raise RuntimeError("Not enough moving frames")
    if markers <= 0:
        raise RuntimeError("No matching community markers")


def main():
    from PIL import Image, ImageChops
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()

    def run(*cmd):
        return subprocess.check_output([args.adb, "-s", args.serial, *cmd], timeout=18)

    def shell(cmd):
        return run("shell", cmd).decode(errors="replace").strip()

    def detail():
        focus = shell("dumpsys window | grep mCurrentFocus")
        return PACKAGE + "/" in focus and "DetailsActivity" in focus

    def frame():
        with Image.open(io.BytesIO(run("exec-out", "screencap", "-p"))) as screen:
            w, h = screen.size
            if w >= h:
                raise RuntimeError("This fixture requires portrait orientation")
            return screen.crop((int(w*.23), int(h*.12), int(w*.77), int(h*.24))).convert("L")

    if "versionCode=9220300 " not in shell(f"dumpsys package {PACKAGE} | grep versionCode"):
        raise RuntimeError("Expected BiliClean host 9220300")
    rows, previous, markers = [], None, 0
    shell(f"am force-stop {PACKAGE}")
    start = time.monotonic()
    shell(f"am start -a android.intent.action.VIEW -d bilibili://video/{VIDEO} -p {PACKAGE}")
    try:
        for seconds in SAMPLES:
            time.sleep(max(0, start + seconds - time.monotonic()))
            pid = shell(f"pidof -s {PACKAGE} || true")
            row = dict(seconds=seconds, pid=pid, details=detail(),
                       playing=playing(shell('dumpsys media_session | grep -E "package=|state=PlaybackState"')))
            if seconds >= 48 and row["details"]:
                current = frame()
                if previous and previous.size == current.size:
                    hist = ImageChops.difference(previous, current).histogram()
                    row["changed_pct"] = round(100 * sum(hist[13:]) / sum(hist), 2)
                previous = current
            rows.append(row)
            print(row, flush=True)
            if not pid.isdecimal() or pid != rows[0]["pid"]:
                raise RuntimeError("Target process exited or restarted")
            if not markers:
                log = shell(f'logcat -d --pid={pid} -s BiliClean:I | grep "markers video={VIDEO}:" | tail -1')
                event = re.search(r" count=(\d+)", log)
                if event:
                    markers = int(event[1])
    finally:
        args.output.write_text(json.dumps(dict(rows=rows, markers=markers), indent=2), encoding="utf8")
        if rows and rows[0]["pid"] and shell(f"pidof -s {PACKAGE} || true") == rows[0]["pid"] and detail():
            shell(f"input keyevent 127")
    validate(rows, markers)
    print(f"PASS same process, detail activity, playback, moving frames, {markers} markers")


if __name__ == "__main__":
    main()
