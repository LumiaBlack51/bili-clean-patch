"""Collect per-process resource use and UID socket counts during an existing playback test.
Start just before mi922-pause.py with the same serial and a fresh --out directory.
The sampler finishes early when the initial process disappears.
No addresses, packet contents or identifiers of other apps are emitted.
"""
import argparse
import csv
import os
import re
import subprocess
import time
from pathlib import Path

PKG = 'tv.danmaku.bili'
FIELDS = 'time pid ticks threads rss_kb anon_kb swap_kb fd_capacity mem_available_kb tcp established syn_sent close_wait udp'.split()


def command(pid, uid):
    return f"""p=/proc/{int(pid)}
test "$(cat $p/comm 2>/dev/null)" = {PKG} || exit 2
date +%T.%3N
awk '{{print $1,$14+$15}}' $p/stat
awk '/^(Threads|VmRSS|RssAnon|VmSwap|FDSize|MemAvailable):/ {{a[$1]=$2}} END{{print a["Threads:"],a["VmRSS:"],a["RssAnon:"],a["VmSwap:"],a["FDSize:"],a["MemAvailable:"]}}' $p/status /proc/meminfo
awk '$8=={int(uid)} {{n++;c[$4]++}} END{{print n+0,c["01"]+0,c["02"]+0,c["08"]+0}}' /proc/net/tcp /proc/net/tcp6 || exit 3
awk '$8=={int(uid)} {{n++}} END{{print n+0}}' /proc/net/udp /proc/net/udp6 || exit 4
"""


def collect(adb, folder, seconds):
    def shell(cmd):
        return subprocess.check_output([*adb, 'shell', cmd], timeout=8, text=True).strip()
    match = re.fullmatch(r'package:tv\.danmaku\.bili uid:(\d+)',
                         shell('pm list packages --user current -U ' + PKG))
    if not match or shell("getconf CLK_TCK") != '100':
        raise RuntimeError('Unexpected UID or clock tick rate')
    uid = int(match[1])
    for _ in range(100):
        if (folder / 'trials.csv').exists():
            pid = shell('pidof tv.danmaku.bili || true')
            if pid.isdigit():
                break
        time.sleep(.2)
    else:
        raise RuntimeError('No trial started')
    cmd = command(pid, uid)
    start = time.monotonic()
    with (folder / 'resources.csv').open('x', newline='') as f:
        writer = csv.writer(f, lineterminator='\n')
        writer.writerow(FIELDS)
        for tick in range(seconds):
            time.sleep(max(0, start + tick - time.monotonic()))
            try:
                data = shell(cmd).split()
            except subprocess.CalledProcessError as e:
                if e.returncode == 2:
                    return
                raise
            if len(data) != len(FIELDS) or data[1] != pid or not all(v.isdigit() for v in data[1:]):
                raise ValueError('Incomplete resource sample')
            writer.writerow(data)
            f.flush()


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--serial', required=True)
    parser.add_argument('--out', type=Path, required=True)
    parser.add_argument('--seconds', type=int, default=48)
    args = parser.parse_args()
    if args.out.exists() or not 1 <= args.seconds <= 360:
        parser.error('Start before a new trial and sample 1 to 360 seconds')
    adb = Path(os.environ['ANDROID_HOME']) / 'platform-tools' / 'adb.exe'
    collect([adb, '-s', args.serial], args.out, args.seconds)
