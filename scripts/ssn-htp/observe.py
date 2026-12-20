"""Read-only, foreground playback sampling for the selected Android test device.

Collect process identity and coarse status only. Does not use media keys, touch
the app, change device settings, clear system logs or read media titles.
"""
import argparse
import csv
import os
from pathlib import Path
import re
import subprocess
import time

APP = "tv.danmaku.bili"

def media(text):
    for group in re.split(r"(?=\bpackage=)",text):
        if re.match(r"package=tv\.danmaku\.bili(?:\s|$)",group):
            item=re.search(r"state=PlaybackState\s*\{state=([A-Z_]+)\(\d+\), position=(-?\d+)",group)
            if item:
                return item.group(1),int(item.group(2))
    return "UNREPORTED",None

def pid_command(packages):
    match = re.search(r"^package:tv[.]danmaku[.]bili uid:([0-9]+)$", packages, re.M)
    if not match:
        raise ValueError("Cannot identify foreground user's Bili UID")
    # On the Ace 6, pidof -s can select a same-named helper under another UID.
    return ("ps -A -o UID,PID,NAME | awk '"
            f'$1 == {match[1]} && $3 == "{APP}" '
            "{pid=$2; n++} END {if(n==1) print pid; else print \"absent\"}'")

class PauseCheck:
    """Check one uninterrupted series of player samples at normal speed.

    Start paused. Resume, play several seconds, then pause again to refresh
    players that publish a position only when playback state changes.
    """
    SCREENS = {"UnitedBizDetailsActivity", "StoryTransparentActivity", "StoryVideoActivity"}

    def __init__(self, minimum_s, period_s):
        self.period_s = period_s
        self.minimum_s = minimum_s
        self.screen = None
        self.resumed = False
        self.stopped = False
        self.last_pause = None

    def observe(self, elapsed, screen, state, position):
        if screen not in self.SCREENS or (self.screen and screen != self.screen):
            raise ValueError("Playback screen changed or lost focus")
        if state not in ("PAUSED", "PLAYING") or position is None or position < 0:
            raise ValueError("Missing playback state or position")
        if self.screen is None:
            if state != "PAUSED":
                raise ValueError("Start observation on a confirmed pause")
            self.screen = screen
            self.start = elapsed
            self.position = position
        elif not 0 < elapsed - self.last_time <= self.period_s * 1.5 + 0.25:
            raise ValueError("Missing samples in playback observation")
        self.last_time = elapsed
        if not self.resumed:
            if state == "PAUSED":
                if abs(position - self.position) > 500:
                    raise ValueError("Position moved during pause")
                self.last_pause = elapsed
                return
            if self.last_pause - self.start < self.minimum_s:
                raise ValueError("Insufficient confirmed pause time")
            if abs(position - self.position) > 2000 * self.period_s + 500:
                raise ValueError("Playback resumed away from the paused position")
            self.resumed = True
            self.resume_at = elapsed
            self.resume_position = self.current = position
            return
        if self.stopped:
            if state != "PAUSED" or abs(position - self.current) > 500:
                raise ValueError("Playback changed after the second pause")
            return
        if (position < self.current - 500 or
                position - self.resume_position > (elapsed - self.resume_at + self.period_s) * 2000 + 500):
            raise ValueError("Position jump during playback")
        self.stopped = state == "PAUSED"
        self.current = position

    def finish(self):
        if not self.resumed or self.current - self.resume_position < 2000:
            raise ValueError("No confirmed resume with at least 2 s of progress")
        return round(self.last_pause - self.start, 2)

def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial",required=True)
    parser.add_argument("--out",required=True,type=Path)
    parser.add_argument("--seconds",type=int,default=180)
    parser.add_argument("--period",type=int,default=5)
    parser.add_argument("--verify-pause",type=int,metavar="SECONDS",
                        help="Start paused, resume after the minimum observed hold, then pause again")
    args=parser.parse_args()
    if not 1<=args.period<=args.seconds<=3600: parser.error("Invalid sampling interval")
    check = None
    if args.verify_pause is not None:
        if not 1 <= args.verify_pause <= args.seconds - 2 * args.period:
            parser.error("Allow time for both resume and a later position sample")
        check = PauseCheck(args.verify_pause, args.period)
    def shell(cmd):
        r=subprocess.run([Path(os.environ["ANDROID_HOME"])/"platform-tools/adb.exe","-s",
                          args.serial,"shell",cmd],capture_output=True,text=True,
                         encoding="utf-8",errors="replace",timeout=15,check=True)
        return r.stdout.strip()
    lookup = pid_command(shell(f"cmd package list packages --user current -U {APP}"))
    initial = shell(lookup)
    if not initial.isdigit():raise RuntimeError("No foreground Bili process")
    since=time.monotonic()
    args.out.parent.mkdir(parents=True,exist_ok=True)
    with args.out.open("w",encoding="utf8",newline="") as stream:
        out=csv.writer(stream)
        out.writerow(["elapsed_s","clock","same_process","screen","session","reported_position_ms"])
        for due in range(0,args.seconds+1,args.period):
            time.sleep(max(0,due+since-time.monotonic()))
            result=shell(f"date +%T; {lookup}; "
                         "dumpsys window | grep -m1 'mCurrentFocus=' || echo unknown; "
                         "dumpsys media_session | grep -E 'package=|state=PlaybackState' || true")
            clock,pid,window,*rest=result.splitlines()
            state,pos=media("\n".join(rest))
            view=re.search(r"tv[.]danmaku[.]bili/(?:[\w.]+[.])?([\w$]+Activity)\b",window)
            row=[round(time.monotonic()-since,2),clock,int(pid==initial),
                 view[1] if view else "other",state,pos]
            out.writerow(row)
            stream.flush()
            if due%30==0 or due==args.seconds or pid!=initial:print(*row,flush=True)
            if pid!=initial: raise SystemExit("App exited or restarted")
            if check:
                try:
                    check.observe(row[0], row[3], state, pos)
                except ValueError as exc:
                    raise SystemExit(str(exc)) from exc
    if check:
        try:
            print("Confirmed pause span (s):", check.finish(), "and progress after resume")
        except ValueError as exc:
            raise SystemExit(str(exc)) from exc

if __name__=="__main__":
    main()
