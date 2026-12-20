"""One foreground playback trial on a designated muted Xiaomi 13 Pro. No installs."""
import argparse
import csv
import os
from pathlib import Path
import re
import subprocess
import time

PACKAGE = "tv.danmaku.bili"
DETAIL = "UnitedBizDetailsActivity"
STORY = "StoryTransparentActivity"
DIRECT = "StoryVideoActivity"


def check(condition, reason):
    if not condition:
        raise RuntimeError(reason)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--apk-sha256", required=True)
    parser.add_argument("--page", choices=["direct", "detail", "story"], default="story")
    parser.add_argument("--action", choices=["media", "touch", "play"], default="media")
    parser.add_argument("--seconds", type=int, default=44)
    parser.add_argument("--play-before-pause", type=int, default=0, metavar="SECONDS")
    parser.add_argument("--hold-final", type=int, default=36, metavar="SECONDS",
                        help="Observe the final pause for delayed errors (default 36, 0 disables)")
    parser.add_argument("--out", required=True, type=Path)
    args = parser.parse_args()
    check(args.seconds in range(40, 301, 2), "Use an even duration from 40 to 300 s")
    check(args.hold_final in range(0, 301, 2), "Use an even final hold from 0 to 300 s")
    check(args.action != "touch" or args.page != "detail", "Single tap only in Story")
    check(0 <= args.play_before_pause <= 60 and
          (not args.play_before_pause or args.action != "play"), "Invalid pause delay")
    adb = Path(os.environ["ANDROID_HOME"]) / "platform-tools/adb.exe"

    def shell(cmd):
        return subprocess.check_output([adb, "-s", args.serial, "shell", cmd],
                                       timeout=20, encoding="utf8", errors="replace").strip()

    def focus():
        current = shell("dumpsys window | grep mCurrentFocus= || true")
        if PACKAGE + "/" in current:
            return current.split(".")[-1].rstrip("}")
        return "launcher" if "com.miui.home.launcher" in current else "other"

    def state():
        data = shell("dumpsys media_session | grep -E 'package=|state=PlaybackState' || true")
        match = re.search(r"package=tv\.danmaku\.bili\s+(?:(?!package=).)*?"
                          r"state=PlaybackState\s*\{state=([A-Z_]+)\(\d+\), position=(-?\d+)", data, re.S)
        return match.groups() if match else ("NA", "")

    def silent():
        audio = shell('dumpsys audio | grep -A9 "^- STREAM_MUSIC:"')
        check("Devices: speaker(2)" in audio and "2 (speaker): 0," in audio and
              "streamVolume:0" in audio, "Unexpected media volume or audio route")

    def pid():
        return shell("ps -A -o UID,PID,NAME | awk '$1==" + uid +
                     " && $3==\"tv.danmaku.bili\" {print $2}'")

    def guard():
        silent()
        check(pid() == original and focus() == target, "Playback activity or process changed")

    def key(command):
        guard()
        check(PACKAGE + "/" in shell('dumpsys media_session | grep "Media button session"'),
              "Unexpected media button recipient")
        shell("input keyevent KEYCODE_MEDIA_" + command)

    check(shell("getprop ro.product.device") == "nuwa" and
          shell("wm size").endswith("1080x2400"), "Unsupported device or resolution")
    uid = shell("pm list packages --user current -U tv.danmaku.bili").split("uid:")[-1]
    check(uid.isdigit(), "Ambiguous app UID")
    apk = shell("pm path tv.danmaku.bili").removeprefix("package:")
    check(re.fullmatch(r"/data/app/[A-Za-z0-9.~/=_+-]+/base\.apk", apk) and
          shell("sha256sum " + apk).split()[0] == args.apk_sha256.lower(), "Unexpected APK")
    silent()
    target = dict(direct=DIRECT, story=STORY, detail=DETAIL)[args.page]
    check(focus() == "launcher" or (focus() in (DIRECT, STORY, DETAIL) and state()[0] == "PAUSED"),
          "Start from launcher or paused player")
    args.out.mkdir(parents=True, exist_ok=False)
    name = args.page + "-" + args.action
    if args.play_before_pause:
        name += "-delay" + str(args.play_before_pause)
    if focus() != "launcher":
        shell("input keyevent KEYCODE_HOME")
        time.sleep(.85)
    check(focus() == "launcher", "Not at launcher")
    shell("am force-stop tv.danmaku.bili")
    launch = shell('date "+%m-%d %T.%3N"')
    with (args.out / "trials.csv").open("x", newline="") as f:
        writer = csv.writer(f)
        writer.writerow(["trial", "profile", "action", "launch", "seconds", "hold_final"])
        writer.writerow([name, args.apk_sha256, args.action, launch, args.seconds, args.hold_final])
    route = "story/114166220200176" if target == DIRECT else "video/BV1DNQUYsEqU"
    shell("am start -W -a android.intent.action.VIEW -d bilibili://" + route + " -p " + PACKAGE)
    expected = DIRECT if target == DIRECT else DETAIL
    for _ in range(20):
        if focus() == expected and state()[0] == "PLAYING":
            break
        time.sleep(.25)
    else:
        raise RuntimeError("No initial playback")
    original = pid()
    check(original.isdigit(), "No unique main process")
    if target == STORY:
        time.sleep(.6)
        check(focus() == DETAIL and pid() == original, "Lost detail page")
        shell("input tap 510 880; sleep .46; if dumpsys window | grep mCurrentFocus | "
              "grep -q UnitedBizDetailsActivity; then input tap 1017 1665; fi")
        time.sleep(1.65)
    elif target == DIRECT:
        time.sleep(2.5)
    if args.play_before_pause:
        guard()
        time.sleep(args.play_before_pause)
    guard()
    check(state()[0] == "PLAYING", "Not playing")
    if args.action == "touch":
        shell("input tap 489 830")
    elif args.action == "media":
        key("PAUSE")
    time.sleep(.65)
    with (args.out / "samples.csv").open("x", newline="") as sf, \
            (args.out / "threads.csv").open("x", newline="") as tf:
        samples, threads = csv.writer(sf), csv.writer(tf)
        samples.writerow("trial time same_pid activity state ms stack phase".split())
        threads.writerow("trial time total default ijk codec pool net threads players running".split())

        def record(phase="trial"):
            stamp = shell("date +%T.%3N")
            same, page, media = pid() == original, focus(), state()
            log = shell(f'logcat -b crash -d -T "{launch}" --pid={original} -s libc:F')
            stack = "stack corruption" in log
            samples.writerow([name, stamp, int(same), page, *media, int(stack), phase])
            sf.flush()
            check(not stack and same and page == target, "Native error or playback session lost")
            return media[0]

        start = time.monotonic()
        for second in range(args.seconds + 1):
            time.sleep(max(0, start + second - time.monotonic()))
            try:
                lines = shell("date +%T.%3N; ps -T -p " + original + " -o TID,COMM,STAT").splitlines()
            except subprocess.CalledProcessError:
                # ps can lose the process between two media samples. Record the
                # PID-scoped crash log before propagating a sampling failure.
                record()
                raise
            names = re.findall(r"\[(.*?)\]", "\n".join(lines))
            groups = ("^DefaultDispatch", "^ijk", "codec", "^pool-", "http|moss|dns",
                      "^Thread-", "^ijk_item_msg")
            threads.writerow([name, lines[0], len(names),
                              *(sum(bool(re.search(p, v, re.I)) for v in names) for p in groups),
                              sum(bool(re.search(r"\]\s+R", v)) for v in lines)])
            tf.flush()
            if second % 2 == 0:
                check(record() == ("PLAYING" if args.action == "play" else "PAUSED"), "State changed")
        if args.action != "play":
            key("PLAY")
            time.sleep(1)
            check(record() == "PLAYING", "Did not resume")
            time.sleep(3)
        key("PAUSE")
        time.sleep(.7)
        hold_start = time.monotonic()
        check(record() == "PAUSED", "Final pause failed")
        for second in range(2, args.hold_final + 1, 2):
            time.sleep(max(0, hold_start + second - time.monotonic()))
            check(record("hold") == "PAUSED", "Final pause interrupted")


if __name__ == "__main__":
    main()
