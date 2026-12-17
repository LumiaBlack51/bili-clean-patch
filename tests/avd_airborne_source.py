"""Smoke-test manual source selection on a disposable, onboarded portrait AVD.

Run with the settings bottom tab visible. Changes the source to the backup
and then to automatic. Requires network and the public sample to have markers.
"""
import argparse
import re
import subprocess
import time
import xml.etree.ElementTree as ET


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--serial", required=True)
    args = parser.parse_args()
    if not re.fullmatch(r"emulator-\d+", args.serial):
        parser.error("Use a disposable Android emulator")

    def shell(command):
        return subprocess.check_output(
            [args.adb, "-s", args.serial, "shell", command], timeout=20
        ).decode("utf-8", errors="replace").strip()

    def controls():
        for _ in range(8):
            data = shell(
                "rm -f /data/local/tmp/bc-ui.xml; "
                "uiautomator dump /data/local/tmp/bc-ui.xml >/dev/null; "
                "if test -s /data/local/tmp/bc-ui.xml; then cat /data/local/tmp/bc-ui.xml; fi"
            )
            if data.startswith("<?xml"):
                return list(ET.fromstring(data).iter("node"))
            time.sleep(1.2)
        raise RuntimeError("Could not read UI")

    def tap(prefix, scrolls=0):
        for step in range(scrolls + 1):
            tree = controls()
            for node in tree:
                label = node.get("text") or node.get("content-desc", "")
                if not label.startswith(prefix):
                    continue
                x, y, right, bottom = map(int, re.findall(r"\d+", node.get("bounds")))
                if bottom - y < 18:
                    continue
                shell(f"input tap {(x + right) // 2} {(y + bottom) // 2}")
                time.sleep(1.6)
                return
            if step < scrolls:
                _, _, w, h = map(int, re.findall(r"\d+", tree[0].get("bounds")))
                shell(f"input swipe {w // 2} {h * 7 // 10} {w // 2} {h * 3 // 10} 500")
                time.sleep(1.2)
        raise AssertionError(f"Missing UI control {prefix}")

    def select(option, expected):
        shell("am force-stop tv.danmaku.bili; am start -n tv.danmaku.bili/tv.danmaku.bili.MainActivityV2")
        time.sleep(9)
        tap("设置", 1)
        tap("去广告与空降助手", 3)
        tap("空降源 · ", 7)
        tap(option)
        if not any(n.get("text", "").startswith("空降源 · " + option) for n in controls()):
            raise AssertionError("Source selection did not update")
        shell("input keyevent BACK; sleep 1; input keyevent HOME; sleep 1")
        shell("am force-stop tv.danmaku.bili; am start -a android.intent.action.VIEW"
              " -d bilibili://video/BV1DuZFB8EZi -p tv.danmaku.bili")
        for _ in range(35):
            time.sleep(2)
            pid = shell("pidof tv.danmaku.bili")
            if not pid.isdecimal():
                continue
            line = shell(f'logcat -d --pid={pid} -s BiliClean:I | grep "markers video=BV1DuZFB8EZi:" | tail -1')
            if line:
                if not line.endswith(" · " + expected) or "count=0 " in line:
                    raise AssertionError(f"Expected {expected}, got {line}")
                print(f"PASS {option} after restart, {expected}", flush=True)
                return
        raise AssertionError("No source result after restart")

    backup = "bsb.mugendaimewtype.com"
    try:
        select(backup, backup)
        select("自动切换", "bsb.prts.cc")
    finally:
        shell("rm -f /data/local/tmp/bc-ui.xml")


if __name__ == "__main__":
    main()
