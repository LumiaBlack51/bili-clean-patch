"""Read-only correlation of BiliClean stack checks and audio events. No raw logs on disk."""
import argparse
import json
from datetime import datetime, timedelta
from pathlib import Path
import re
import subprocess

PACKAGE = "tv.danmaku.bili"


def stamp(line, today):
    # logcat and AudioService omit the year, and use different millisecond separators.
    year = today.year - int(line[:5] > today.strftime("%m-%d"))
    return datetime.strptime(f"{year}-{line[:14]}.{line[15:18]}", "%Y-%m-%d %H:%M:%S.%f")


def events(crash, audio, now, metrics=''):
    rows = []
    for line in crash.splitlines():
        match = re.match(r"^(\d\d-\d\d \d\d:\d\d:\d\d\.\d{3})\s+(\d+)\s+(\d+)\s+F libc\s*: stack corruption detected", line)
        if match:
            rows.append((stamp(match[1], now), "stack_check", int(match[2]), int(match[3])))
    for line in audio.splitlines():
        line = line.strip()
        if not re.match(r"^\d\d-\d\d \d\d:\d\d:\d\d:\d{3} ", line):
            continue
        if "BluetoothActiveDeviceChanged for A2DP" in line and " -> " in line:
            kind = "a2dp_off" if line.endswith(" -> null") else "a2dp_active"
        elif "A2DP sink device" in line and "now available" in line:
            kind = "a2dp_available"
        elif "A2DP device" in line and "made unavailable" in line:
            kind = "a2dp_unavailable"
        else:
            continue
        rows.append((stamp(line, now), kind, None, None))
    for line in metrics.splitlines():
        match = re.search(
            r"\{audio\.track\.\d+, \((\d\d-\d\d \d\d:\d\d:\d\d\.\d{3})\), "
            r"\(tv\.danmaku\.bili, [^)]*\), \(.*?event#=(pause|flush|start|stop)\b", line)
        if match:
            rows.append((stamp(match[1], now), "track_" + match[2], None, None))
    return sorted(rows)


def summarize(rows):
    result = []
    for when, kind, pid, tid in rows:
        if kind != "stack_check":
            continue
        nearby = [{"event": event, "offset_ms": round((other - when).total_seconds() * 1000)}
                  for other, event, _, _ in rows
                  if event != "stack_check" and abs(other - when) <= timedelta(seconds=30)]
        result.append(dict(time=when.isoformat(timespec="milliseconds"), pid=pid, tid=tid,
                           nearby_audio=nearby))
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--serial", required=True)
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()

    def shell(command):
        return subprocess.check_output([args.adb, "-s", args.serial, "shell", command],
                                       timeout=30).decode(errors="replace")

    now = datetime.fromisoformat(shell("date +%Y-%m-%dT%H:%M:%S").strip())
    uid = re.search(r"^package:tv\.danmaku\.bili uid:(\d+)\s*$",
                    shell(f"pm list packages --user current -U {PACKAGE}"), re.M)
    if not uid:
        raise RuntimeError("No BiliClean host for the current Android user")
    crash = shell(f"logcat -d -b crash -v threadtime --uid={uid[1]}")
    audio = shell("dumpsys audio | grep -i a2dp || true")
    metrics = shell("dumpsys media.metrics | grep -F 'tv.danmaku.bili,' | grep -F 'audio.track.' || true")
    rows = summarize(events(crash, audio, now, metrics))
    output = dict(captured=now.isoformat(), stack_checks=rows,
                  note="Negative offsets precede the stack check. Logs are bounded and may omit events.")
    args.output.write_text(json.dumps(output, indent=2), encoding="utf8")
    print(len(rows), "stack checks")


if __name__ == "__main__":
    main()
