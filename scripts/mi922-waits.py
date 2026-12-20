"""Summarize cold-start Xiaomi scheduler traces locally. Requires perfetto 0.60.0.

One trace per trial. Use the main PID recorded independently at playback or crash.
The name and sleep interval filter finds candidates, not a function identity.
"""
import argparse
import csv
from datetime import datetime, timezone, timedelta
from pathlib import Path
import sys

from perfetto.trace_processor import TraceProcessor


def summarize(tp, pid, *, phases=False):
    def query(sql):
        return list(tp.query(sql))

    matches = query(f"""SELECT upid FROM process
                        WHERE pid={pid} AND name='tv.danmaku.bili'""")
    if len(matches) != 1:
        raise ValueError("Missing or ambiguous process")
    upid = matches[0].upid
    if query("SELECT name FROM stats WHERE severity='data_loss' AND value>0"):
        raise ValueError("Perfetto reported data loss")
    clocks = query("""SELECT ts, clock_value-ts AS delta FROM clock_snapshot
                      WHERE clock_name='REALTIME' ORDER BY ts""")
    if not clocks:
        raise ValueError("No REALTIME clock snapshots")

    def wall(ts):
        offset = min(clocks, key=lambda c: abs(c.ts - ts)).delta
        return datetime.fromtimestamp((ts + offset) / 1e9,
                                      timezone(timedelta(hours=8))).strftime("%H:%M:%S.%f")

    waits = query(f"""
        SELECT t.name,t.tid,t.utid,s.ts,s.dur,
               (SELECT min(ts) FROM sched WHERE utid=t.utid) AS first_run
        FROM thread_state s JOIN thread t USING(utid)
        WHERE t.upid={upid} AND t.name GLOB 'Thread-[0-9]*' AND s.state='S'
          AND s.dur BETWEEN 29990000000 AND 30010000000
        ORDER BY s.ts""")
    def activity(utid, start, stop):
        events = query(f"""
            SELECT s.ts,t.name AS waker,s.irq_context
            FROM thread_state s LEFT JOIN thread t ON s.waker_utid=t.utid
            WHERE s.utid={utid} AND s.ts>={start} AND s.ts<{stop}
            ORDER BY s.ts""")

        def first(prefix):
            event = next((e for e in events if (e.waker or "").startswith(prefix)), None)
            return round((event.ts - start) / 1e6, 3) if event else ""

        return [events[0].irq_context if events else "",
                first("Dns_"), first("binder:"), first("dp_rx_thread_")]

    if phases:
        ijk = query(f"""SELECT count(*) AS n FROM thread
                        WHERE upid={upid} AND name GLOB 'ijk*'""")[0].n
        errors = query("""SELECT sum(value) AS n FROM stats
                          WHERE name='ftrace_setup_errors'""")[0].n or 0
    seen = set()
    for w in waits:
        end = w.ts + w.dur
        row = [pid, w.tid, w.name, wall(w.first_run), wall(w.ts), round(w.dur / 1e6, 6),
               wall(end), *activity(w.utid, end, end + 500000000)]
        if phases:
            # Only the first observed sleep has an independent startup window.
            initial = ["", "", ""]
            if w.utid not in seen:
                initial = activity(w.utid, w.first_run, min(w.ts, w.first_run + 500000000))[1:]
                seen.add(w.utid)
            row.extend([*initial, ijk, errors])
        yield row


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("trace", type=Path)
    parser.add_argument("pid", type=int)
    parser.add_argument("--phases", action="store_true",
                        help="Add first-run wakers, IJK thread count and ftrace setup warnings")
    args = parser.parse_args()
    writer = csv.writer(sys.stdout, lineterminator="\n")
    columns = "pid tid thread first_run sleep_start sleep_ms wake irq dns_ms binder_ms rx_ms"
    if args.phases:
        columns += " startup_dns_ms startup_binder_ms startup_rx_ms ijk_threads ftrace_setup_errors"
    writer.writerow(columns.split())
    with TraceProcessor(trace=str(args.trace)) as processor:
        writer.writerows(summarize(processor, args.pid, phases=args.phases))
