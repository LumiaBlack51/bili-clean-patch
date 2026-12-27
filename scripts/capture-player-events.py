"""Collect a redacted timeline of Bili player failures and skips. Read-only."""
import argparse
from datetime import datetime
import json
import os
from pathlib import Path
import re
import subprocess

PACKAGE = "tv.danmaku.bili"
LOG = re.compile(r"^((?:\d{4}-)?\d\d-\d\d \d\d:\d\d:\d\d\.\d{3})\s+(\d+)\s+(\d+)\s+\w\s+([^ :]+)\s*: (.*)$")
PRESSURE = re.compile(
    r"story pressure count=(\d+) low=(\d+) confirm=(\d+) textures=(-?\d+) "
    r"window=([012]) gc=(true|false) after=(-?\d+)"
)
STORY = PACKAGE + "/com.bilibili.video.story."
PLAYER_PAGES = {STORY + name: name for name in ("StoryVideoActivity", "StoryTransparentActivity")}
PLAYER_PAGES[PACKAGE + "/com.bilibili.ship.theseus.detail.UnitedBizDetailsActivity"] = "UnitedBizDetailsActivity"
ROUTE_EVENTS = {
    "Requested details": "details_requested",
    "Details resumed": "details_resumed",
    "Requested details fullscreen": "details_fullscreen_requested",
    "No active Story router": "story_fallback",
    "Story rotation fallback failed": "story_fallback_failed",
}
ORIENTATIONS = {"0": "landscape", "1": "portrait", "6": "sensor_landscape",
                "8": "reverse_landscape", "11": "user_landscape"}


def chronological(rows, captured):
    # Older captures may lack logcat's year modifier. Treat the short-lived
    # buffers as close to the device clock, never rewrite dated exit records.
    dated = [r["clock"] for r in rows if len(r["clock"]) == 23]
    anchor = captured or (datetime.fromisoformat(max(dated)) if dated else None)
    if not anchor and rows:
        # Relative ordering only. The leap year here is never emitted as fact.
        anchor = datetime.fromisoformat("2000-" + rows[0]["clock"])

    def sort_key(row):
        clock = row["clock"]
        if len(clock) == 23:
            return clock
        candidates = []
        for year in (anchor.year - 1, anchor.year, anchor.year + 1):
            try:
                candidates.append(datetime.fromisoformat(f"{year}-{clock}"))
            except ValueError:  # Feb 29
                continue
        if not candidates:
            row["year_inferred"] = None
            return clock
        nearest = min(candidates, key=lambda t: abs(t - anchor))
        stamp = nearest.isoformat(" ", timespec="milliseconds")
        if captured or dated:
            row.update(clock=stamp, year_inferred=True)
        else:
            row["year_inferred"] = None
        return stamp
    return sorted(rows, key=sort_key)


def events(app_log, system_events, exits, captured=None):
    result = []
    for log, system in ((app_log, False), (system_events, True)):
        for line in log.splitlines():
            match = LOG.match(line)
            if not match:
                continue
            clock, pid, tid, tag, msg = match.groups()
            if system:
                if tag == "wm_set_requested_orientation":
                    code, _, component = msg.removeprefix("[").removesuffix("]").partition(",")
                    if component in PLAYER_PAGES and code in ORIENTATIONS:
                        # WindowManager logs the system server's PID, not the player PID.
                        result.append(dict(clock=clock, event="orientation_request",
                                           page=PLAYER_PAGES[component], orientation=ORIENTATIONS[code]))
                    continue
                if tag not in {"am_anr", "am_crash", "am_proc_died", "am_proc_start"}:
                    continue
                fields = msg.lstrip("[").split(",")
                index = 3 if tag == "am_proc_start" else 2
                if len(fields) <= index or fields[index].rstrip("]") != PACKAGE or not fields[1].isdigit():
                    continue
                pid, kind = fields[1], tag
            elif tag == "CleanRoute" and msg in ROUTE_EVENTS:
                kind = ROUTE_EVENTS[msg]
            elif tag == "libc" and msg.startswith("stack corruption detected"):
                kind = "stack_check"
            elif tag == "libc" and msg.startswith("Fatal signal"):
                kind = "fatal_signal"
            elif tag == "BiliClean" and msg == "playback idle; timed media reads suspended":
                kind = "polling_idle"
            elif tag == "BiliClean" and msg.startswith("playback idle ended ms="):
                kind = "polling_active"
            elif tag == "BiliClean" and (probe := PRESSURE.fullmatch(msg)):
                total, low, confirm, textures, window, gc, after = probe.groups()
                result.append(dict(clock=clock, pid=int(pid), event="story_pressure",
                                   fd_count=int(total), low=int(low), confirm=int(confirm),
                                   textures=None if textures == "-1" else int(textures),
                                   preload_window=int(window), gc_requested=gc == "true",
                                   low_after=None if after == "-1" else int(after)))
                continue
            elif tag == "BiliClean" and msg == "paused playback: requested cleanup under FD pressure":
                kind = "paused_gc_requested"
            elif tag == "BiliClean" and msg == "pause-ad blocked":
                kind = "pause_ad_blocked"
            elif tag == "BiliClean" and msg.startswith("seek-request ") and "automatic=true" in msg:
                kind = "auto_seek"
            elif tag == "BiliClean" and msg.startswith("seek-failed"):
                kind = "seek_failed"
            else:
                continue
            # Some native am_crash reports have PID 0. Never attribute these
            # to system_server or infer the app PID from the nearest event.
            row = dict(clock=clock, pid=int(pid) or None, event=kind)
            if not system and tag == "libc":
                row["tid"] = int(tid)
            result.append(row)
    for block in exits.split("ApplicationExitInfo #")[1:]:
        stamp = re.search(r"timestamp=(\d{4}-\d\d-\d\d \d\d:\d\d:\d\d\.\d{3}) pid=(\d+)\b", block)
        reason = re.search(r"\bprocess=tv\.danmaku\.bili reason=(\d+) "
                           r"\(([A-Z_ ]+(?:\([A-Z_ ]+\))?)\).*? status=(\d+)", block)
        if stamp and reason:
            result.append(dict(clock=stamp[1], pid=int(stamp[2]), event="exit_info",
                               reason=reason[2], status=int(reason[3])))
    return chronological(result, captured)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()

    def shell(command):
        return subprocess.check_output(
            [Path(os.environ["ANDROID_HOME"]) / "platform-tools/adb.exe", "-s", args.serial,
             "shell", command], timeout=30, encoding="utf-8", errors="replace")

    packages = shell("pm list packages --user current -U tv.danmaku.bili")
    uid = re.search(r"^package:tv\.danmaku\.bili uid:(\d+)\s*$", packages, re.M)
    if not uid:
        parser.error("No Bili app for current Android user")
    now = datetime.fromisoformat(shell("date +%Y-%m-%dT%H:%M:%S").strip())
    app = shell(f"logcat -b main -b crash -d --uid={uid[1]} -v threadtime -v year -s BiliClean:I CleanRoute:I libc:F")
    system = shell("logcat -b events -d -v threadtime -v year -s am_anr:I am_crash:I am_proc_died:I am_proc_start:I"
                   " wm_set_requested_orientation:I | grep -F 'tv.danmaku.bili' || true")
    rows = events(app, system, shell("dumpsys activity exit-info tv.danmaku.bili"), now)
    data = dict(captured=now.isoformat(), events=rows,
                limits="Buffers expire independently. UID logs may include child processes. "
                       "Compare PID and timestamp. Requests do not confirm navigation or screen rotation. "
                       "FD counts may include the sampler. A GC request does not confirm reclamation. "
                       "Polling events are not gesture or frame confirmations. No event does not rule out a freeze.")
    args.out.parent.mkdir(parents=True, exist_ok=True)
    args.out.write_text(json.dumps(data, indent=2) + "\n", encoding="utf8")
    print(len(rows), "events")


if __name__ == "__main__":
    main()
