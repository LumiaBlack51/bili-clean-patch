"""Score cold-start playback trials using device timestamps and PID-scoped samples."""
import argparse
import csv
from datetime import datetime
from pathlib import Path


def elapsed(start, stamp):
    def parse(value):
        return datetime.strptime(value.split()[-1], "%H:%M:%S.%f")
    return round((parse(stamp) - parse(start)).total_seconds() % 86400, 3)


def verdict(rows, seconds, hold_final=0):
    if any(r["stack"] == "1" for r in rows):
        return "stack_check"
    if len(rows) < 3:
        return "incomplete"
    first = rows[0]
    if any(r["same_pid"] != "1" or r["activity"] != first["activity"] for r in rows):
        return "interrupted"
    if hold_final:
        i = next((i for i, r in enumerate(rows) if r.get("phase") == "hold"), len(rows))
        if i < 3 or i == len(rows) or any(r.get("phase") != "hold" for r in rows[i:]):
            return "incomplete_hold"
        tail = rows[i - 1:]
        if elapsed(tail[0]["time"], tail[-1]["time"]) < hold_final - .5:
            return "incomplete_hold"
        if any(elapsed(a["time"], b["time"]) > 3.6 for a, b in zip(tail, tail[1:])):
            return "sampling_gap"
        if any(r["state"] != "PAUSED" or r["ms"] != tail[0]["ms"] for r in tail):
            return "hold_interrupted"
        rows = rows[:i]
    # Include the last sample before each media key. Only a resume trial
    # deliberately waits another 3 s between observing PLAYING and pausing.
    playing = first["state"] == "PLAYING"
    through_action = rows if playing else rows[:-1]
    if any(elapsed(a["time"], b["time"]) > 3.6 for a, b in zip(through_action, through_action[1:])):
        return "sampling_gap"
    if playing:
        if (all(r["state"] == "PLAYING" for r in rows[:-1]) and
                rows[-1]["state"] == "PAUSED" and
                elapsed(first["time"], rows[-2]["time"]) >= seconds - .5 and
                int(rows[-1]["ms"]) - int(first["ms"]) > seconds * 500):
            return "played"
        return "incomplete"
    resumed, end = rows[-2:]
    if elapsed(resumed["time"], end["time"]) > 3 + 3.6:
        return "sampling_gap"
    if (first["state"] != "PAUSED" or int(first["ms"]) < 0 or
            any(r["state"] != "PAUSED" or r["ms"] != first["ms"] for r in rows[:-2]) or
            elapsed(first["time"], rows[-3]["time"]) < seconds - .5 or
            resumed["state"] != "PLAYING" or end["state"] != "PAUSED"):
        return "incomplete"
    if (abs(int(resumed["ms"]) - int(first["ms"])) >= 1700 or
            not 2000 < int(end["ms"]) - int(resumed["ms"]) < 11000):
        return "seek_or_stall"
    return "resumed"


def score(folder):
    with (folder / "samples.csv").open(encoding="utf8") as f:
        samples = list(csv.DictReader(f))
    with (folder / "threads.csv").open(encoding="utf8") as f:
        threads = list(csv.DictReader(f))
    seen = set()
    with (folder / "trials.csv").open(encoding="utf8") as f:
        for trial in csv.DictReader(f):
            name, start = trial["trial"], trial["launch"]
            if name in seen:
                raise ValueError(f"Duplicate trial {name}")
            seen.add(name)
            rows = [r for r in samples if r["trial"] == name]
            window = [r for r in threads if r["trial"] == name
                      and 28 <= elapsed(start, r["time"]) <= 31]
            near = window[-1] if window else {}
            result = verdict(rows, int(trial["seconds"]), int(trial.get("hold_final") or 0))
            expected = "played" if trial["action"] == "play" else "resumed"
            if result in ("played", "resumed") and result != expected:
                result = "wrong_action"
            yield dict(**trial, first_s=elapsed(start, rows[0]["time"]) if rows else "",
                       sample_s=elapsed(start, near["time"]) if near else "",
                       total=near.get("total", ""), dispatcher=near.get("default", ""),
                       ijk=near.get("ijk", ""), result=result)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("folder", type=Path)
    args = parser.parse_args()
    results = list(score(args.folder))
    if not results:
        parser.error("No trials")
    with (args.folder / "summary.csv").open("w", newline="", encoding="utf8") as f:
        w = csv.DictWriter(f, fieldnames=results[0].keys(), lineterminator="\n")
        w.writeheader()
        w.writerows(results)
    if any(row["result"] not in {"played", "resumed"} for row in results):
        raise SystemExit(1)
