from datetime import datetime, timedelta
import importlib.util
from pathlib import Path
import unittest

src = Path(__file__).resolve().parents[1] / "scripts" / "score-pause-trials.py"
spec = importlib.util.spec_from_file_location("pause", src)
pause = importlib.util.module_from_spec(spec)
spec.loader.exec_module(pause)


def samples():
    start = datetime(2026, 12, 20, 23, 59, 55)
    return [dict(time=(start + timedelta(seconds=t)).strftime("%H:%M:%S.%f"),
                 same_pid="1", activity="StoryTransparentActivity", state=s, ms=str(p), stack="0")
            for t, s, p in [(0, "PAUSED", 2000), (2, "PAUSED", 2000), (4, "PAUSED", 2000),
                            (5, "PLAYING", 2010), (10, "PAUSED", 7010)]]


class ScoringTest(unittest.TestCase):
    def test_midnight(self):
        self.assertEqual(pause.verdict(samples(), 4), "resumed")

    def test_crash_precedes_process_loss(self):
        rows = samples()
        rows[-1].update(stack="1", same_pid="0", state="NA", ms="")
        self.assertEqual(pause.verdict(rows, 4), "stack_check")

    def test_playback_requires_progress(self):
        rows = samples()
        rows[-1]["ms"] = "2010"
        self.assertEqual(pause.verdict(rows, 4), "seek_or_stall")
        rows[-1]["ms"] = "60000"
        self.assertEqual(pause.verdict(rows, 4), "seek_or_stall")

    def test_incomplete(self):
        self.assertEqual(pause.verdict(samples(), 44), "incomplete")
        self.assertEqual(pause.verdict([], 44), "incomplete")
        rows = samples()
        rows.pop(1)
        self.assertEqual(pause.verdict(rows, 4), "sampling_gap")

    def test_same_page(self):
        rows = samples()
        rows[-2]["activity"] = "UnitedBizDetailsActivity"
        self.assertEqual(pause.verdict(rows, 4), "interrupted")

    def test_continuous_play(self):
        rows = samples()
        for row in rows[:-1]:
            row["state"] = "PLAYING"
        rows[-1]["time"] = "00:00:01.000"
        self.assertEqual(pause.verdict(rows, 5), "played")
        rows[-1]["ms"] = "2222"
        self.assertEqual(pause.verdict(rows, 5), "incomplete")

    def test_delayed_crash_and_hold(self):
        rows = samples()
        self.assertEqual(pause.verdict(rows, 4, 4), "incomplete_hold")
        rows.extend(dict(rows[-1], phase="hold", time=f"00:00:0{s}.000") for s in [7, 9])
        self.assertEqual(pause.verdict(rows, 4, 4), "resumed")
        rows[-1]["state"] = "PLAYING"
        self.assertEqual(pause.verdict(rows, 4, 4), "hold_interrupted")
        rows[-1].update(stack="1", same_pid="0")
        self.assertEqual(pause.verdict(rows, 4, 4), "stack_check")

    def test_play_then_hold(self):
        rows = samples()
        for row in rows[:-1]:
            row["state"] = "PLAYING"
        rows[-1]["time"] = "00:00:01.000"
        rows.append(dict(rows[-1], phase="hold", time="00:00:03.000"))
        self.assertEqual(pause.verdict(rows, 5, 2), "played")
        rows[-1]["time"] = "00:00:09.000"
        self.assertEqual(pause.verdict(rows, 5, 4), "sampling_gap")
        rows[-1]["stack"] = "1"
        self.assertEqual(pause.verdict(rows, 5, 4), "stack_check")

    def test_gaps_between_phases(self):
        for playing, gap_at in [(True, -1), (False, -2), (False, -1)]:
            rows = samples()
            if playing:
                rows[-1]["time"] = "00:00:01.000"
                for row in rows[:-1]:
                    row["state"] = "PLAYING"
            start = len(rows) + gap_at
            end = datetime.strptime(rows[-1]["time"], "%H:%M:%S.%f")
            for seconds in (2, 4):
                stamp = (end + timedelta(seconds=seconds)).strftime("%H:%M:%S.%f")
                rows.append(dict(rows[-1], phase="hold", time=stamp))
            self.assertEqual(pause.verdict(rows, 4, 4), "played" if playing else "resumed")
            for row in rows[start:]:
                t = datetime.strptime(row["time"], "%H:%M:%S.%f")
                row["time"] = (t + timedelta(seconds=120)).strftime("%H:%M:%S.%f")
            with self.subTest(playing=playing, gap_at=gap_at):
                self.assertEqual(pause.verdict(rows, 4, 4), "sampling_gap")
