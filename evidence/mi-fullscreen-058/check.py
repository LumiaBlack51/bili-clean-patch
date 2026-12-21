"""Recompute pause metrics from the Xiaomi samples. CPU times are in 100 Hz ticks."""
import csv
from pathlib import Path
from statistics import median


ROOT = Path(__file__).parent


def samples(filename, trial):
    with (ROOT / filename).open(encoding="utf8") as f:
        return [row for row in csv.DictReader(f) if row["trial"] == trial]


def evaluate(trial):
    media = samples("media.csv", trial)
    marks = {r["phase"]: r for r in media}
    load = "Load" in trial
    index = 6 if load else 3
    begin, end = marks[f"pause{index}"], marks[f"hold{index}"]
    t0, t1 = float(begin["elapsed"]), float(end["elapsed"])
    held = [r for r in media if t0 <= float(r["elapsed"]) <= t1]
    page = "UnitedBizDetailsActivity" if trial.startswith("details") or trial == "smallLoad1" else "StoryVideoActivity"
    assert t1-t0 >= (30 if load else 180)
    assert all(r["page"] == page and r["screen"] == "landscape" and r["state"] == "PAUSED"
               and r["ms"] == begin["ms"] for r in held)
    assert marks["entry"]["page"] == page and marks["entry"]["ms"] == marks["portrait"]["ms"]
    if trial != "warm":
        assert marks["settledBack"]["page"] == page and marks["settledBack"]["screen"] == "portrait"
        assert marks["settledBack"]["ms"] == marks["final"]["ms"]
    pauses = [r for r in media if r["phase"].startswith("pause")]
    for i, paused in enumerate(pauses, 1):
        resumed = marks[f"resume{i}"]
        assert resumed["state"] == "PLAYING" and abs(int(resumed["ms"])-int(paused["ms"])) < 1500
        following = (pauses+[marks["final"]])[i]
        assert int(following["ms"])-int(paused["ms"]) > 1200

    settled = t0 + (4 if load else 20)
    cpu = [r for r in samples("cpu.csv", trial) if settled <= float(r["start"]) < float(r["end"]) <= t1]
    mem = [r for r in samples("memory.csv", trial) if settled <= float(r["elapsed"]) <= t1]
    seconds = sum(float(r["end"])-float(r["start"]) for r in cpu)
    return dict(trial=trial, pause_s=round(t1-t0, 3), paused_ms=begin["ms"],
                resume_delta_ms=int(marks[f"resume{index}"]["ms"])-int(begin["ms"]),
                samples=len(held), cpu_windows=len(cpu),
                readers=median(int(r["readers"]) for r in cpu),
                read_cpu_pct=round(sum(int(r["read_ticks"]) for r in cpu)/seconds, 2),
                process_cpu_pct=round(sum(int(r["cpu_ticks"]) for r in cpu)/seconds, 2),
                threads=median(int(r["threads"]) for r in mem),
                rss_mib=round(median(int(r["rss_kib"]) for r in mem)/1024, 1))


def scrolling(trial):
    phases = {r["phase"]: float(r["elapsed"]) for r in samples("media.csv",trial)}
    data = [r for r in samples("memory.csv",trial) if phases["start"] <= float(r["elapsed"]) <= phases["return"]]
    return dict(trial=trial, samples=len(data), elapsed=phases["return"],
                threads=median(int(r["threads"]) for r in data),
                readers=median(int(r["ijk_read"]) for r in data),
                peak_readers=max(int(r["ijk_read"]) for r in data),
                median_rss_mib=round(median(int(r["rss_kib"]) for r in data)/1024, 1))


if __name__ == "__main__":
    trials = [evaluate(name) for name in ("warm", "details1", "storyLoad1", "detailsLoad2", "smallLoad1", "smallStoryLoad1")]
    with (ROOT/"summary.csv").open("w", newline="", encoding="utf8") as f:
        writer = csv.DictWriter(f, fieldnames=list(trials[0]), lineterminator="\n")
        writer.writeheader()
        writer.writerows(trials)

    swipe = [scrolling(t["trial"]) for t in trials if "Load" in t["trial"]]
    with (ROOT/"scroll.csv").open("w", newline="", encoding="utf8") as f:
        writer = csv.DictWriter(f, fieldnames=list(swipe[0]), lineterminator="\n")
        writer.writeheader()
        writer.writerows(swipe)
