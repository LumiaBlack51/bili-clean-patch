"""Check either Story fullscreen preference on the dedicated guest emulator."""
import argparse
import csv
import os
from pathlib import Path
import re
import subprocess
import time
import xml.etree.ElementTree as ET

PACKAGE = "tv.danmaku.bili"
STORY = "com.bilibili.video.story.StoryVideoActivity"
DETAILS = "com.bilibili.ship.theseus.detail.UnitedBizDetailsActivity"
PORT, LAND = "1080x2400", "2400x1080"


def require(ok, message):
    if not ok:
        raise RuntimeError(message)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--in-story", action="store_true",
                        help="Expect direct Story fullscreen with the details setting turned off")
    parser.add_argument("--current", action="store_true", help="Use the open 1047 Story fixture")
    parser.add_argument("--playing", action="store_true", help="Request fullscreen during playback")
    parser.add_argument("--swipe", action="store_true", help="Visit the next Story and come back first")
    parser.add_argument("--seconds", type=int, default=190, help="Duration of the long pause")
    options = parser.parse_args()
    target = STORY if options.in_story else DETAILS
    require(options.seconds > 0, "Pause duration must be positive")
    adb = [Path(os.environ["ANDROID_HOME"]) / "platform-tools/adb.exe", "-s", options.serial]

    def run(*args):
        return subprocess.check_output([*adb, *args], encoding="utf8", errors="replace", timeout=35).strip()

    def shell(command):
        return run("shell", command)

    require(re.fullmatch(r"emulator-\d+", options.serial)
            and run("emu", "avd", "name").splitlines()[0] == "bili-clean-api36"
            and shell("getprop ro.kernel.qemu") == "1", "Use the dedicated guest emulator")

    with options.out.open("x", encoding="utf8", newline="") as file:
        writer = csv.writer(file, lineterminator="\n")
        writer.writerow(["clock", "phase", "pid", "activity", "screen", "state", "position_ms"])
        if not options.current:
            shell("am force-stop " + PACKAGE)
            shell("am start -a android.intent.action.VIEW -d bilibili://story/116470722010516 -p " + PACKAGE)
        main_pid = None

        def snapshot():
            text = shell("date +%T.%3N; pidof tv.danmaku.bili; "
                         "dumpsys window | grep -E 'mCurrentFocus=|init=.*cur='; "
                         "dumpsys media_session | grep -E 'package=|state=PlaybackState'")
            match = re.search(r"package=tv\.danmaku\.bili\s+(?:(?!package=).)*?"
                              r"state=PlaybackState\s*\{state=([A-Z_]+)\(\d+\), position=(-?\d+)", text, re.S)
            state, ms = (match[1], int(match[2])) if match else ("NONE", -1)
            return text, state, ms

        def expect(phase, page, screen, expected, timeout=8, position=None):
            nonlocal main_pid
            deadline = time.monotonic() + timeout
            while True:
                raw, state, ms = snapshot()
                ids = raw.splitlines()[1].split()
                if main_pid and main_pid not in ids:
                    raise RuntimeError("Main process lost during " + phase)
                if (PACKAGE + "/" + page in raw and "cur=" + screen + " " in raw
                        and state == expected and ms >= 0 and len(ids) == 1 and ids[0].isdigit()
                        and (position is None or abs(ms - position) < 1500)):
                    main_pid = ids[0]
                    row = [raw[:12], phase, main_pid, page.split(".")[-1], screen, state, ms]
                    writer.writerow(row)
                    file.flush()
                    if phase != "hold":
                        print(*row, flush=True)
                    return ms
                if time.monotonic() > deadline:
                    raise RuntimeError(f"{phase} did not reach {page} {screen} {expected}, last {state} {ms}")
                time.sleep(.45)

        def touch(command, page):
            require(PACKAGE + "/" + page in shell("dumpsys window | grep mCurrentFocus")
                    and main_pid in shell("pidof " + PACKAGE).split(), "Focus or process changed")
            shell("input " + command)

        def controls():
            for _ in range(3):
                try:
                    text = shell("f=/data/local/tmp/story-details-$$.xml; "
                                 "uiautomator dump --compressed $f >/dev/null && cat $f && rm $f")
                    return list(ET.fromstring(text[text.index("<hierarchy"):]).iter("node"))
                except (ET.ParseError, ValueError, subprocess.CalledProcessError):
                    time.sleep(.5)
            raise RuntimeError("Missing Story controls")

        def toggle():
            touch("tap 1200 510; sleep 0.065; input tap 1200 510", target)
            time.sleep(1.2)

        expect("story", STORY, PORT, "PLAYING", timeout=105)
        def is_fixture(nodes):
            return any(x.get("resource-id") == PACKAGE + ":id/title" and "1047" in x.get("text", "")
                       for x in nodes)

        time.sleep(7)
        if options.swipe:
            require(is_fixture(controls()), "Unexpected starting video")
            for _ in range(3):
                touch("swipe 460 1620 460 435 390", STORY)
                time.sleep(3)
                nodes = controls()
                if not is_fixture(nodes) and any(x.get("resource-id") == PACKAGE + ":id/title" for x in nodes):
                    break
            else:
                raise RuntimeError("Swipe did not change video")
            expect("next", STORY, PORT, "PLAYING", timeout=15)
            touch("swipe 450 470 450 1700 390", STORY)
            time.sleep(3)
            expect("return", STORY, PORT, "PLAYING", timeout=15)
        position = None
        if not options.playing:
            touch("tap 510 940", STORY)
            position = expect("before", STORY, PORT, "PAUSED")
        nodes = controls()
        require(is_fixture(nodes), "Unexpected source video")
        buttons = [x for x in nodes if x.get("resource-id") == PACKAGE + ":id/story_ctrl_fullscreen_watch"]
        require(len(buttons) == 1, "Missing or ambiguous Story fullscreen control")
        left, top, right, bottom = map(int, re.findall(r"\d+", buttons[0].get("bounds")))
        touch(f"tap {(left + right) // 2} {(top + bottom) // 2}", STORY)
        state = "PLAYING" if options.playing else "PAUSED"
        expect("handoff", target, LAND, state, timeout=35, position=position)
        time.sleep(2)
        last = expect("settled", target, LAND, state, position=position)
        if not options.playing:
            toggle()
            expect("first_resume", target, LAND, "PLAYING", position=last)
        else:
            last = None
        for i, duration in enumerate((2, options.seconds, 4), 1):
            time.sleep(8)
            toggle()
            paused = expect(f"pause{i}", target, LAND, "PAUSED")
            if last is not None:
                require(1200 < paused - last < 14000, "No normal progress after resuming")
            last = paused
            until = time.monotonic() + duration
            while time.monotonic() < until:
                time.sleep(min(4, max(0, until - time.monotonic())))
                require(expect("hold", target, LAND, "PAUSED") == paused, "Paused position changed")
            toggle()
            expect(f"resume{i}", target, LAND, "PLAYING", position=paused)
        time.sleep(8)
        toggle()
        end = expect("final", target, LAND, "PAUSED")
        require(1200 < end - last < 14000, "Last resume stalled")
        touch("keyevent KEYCODE_BACK", target)
        expect("exit_fullscreen", target, PORT, "PAUSED", timeout=15, position=end)
        time.sleep(2)
        expect("no_loop", target, PORT, "PAUSED", position=end)
        require(not shell(f"logcat -d -b crash --pid={main_pid} -s libc:F AndroidRuntime:E "
                          "| grep -E 'stack corruption|Fatal signal|FATAL EXCEPTION' || true"),
                "Crash event observed")
        print("PASS", flush=True)


if __name__ == "__main__":
    main()
