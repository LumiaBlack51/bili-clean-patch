import importlib.util
from pathlib import Path
import unittest

src = Path(__file__).resolve().parents[1] / "scripts" / "ssn-htp" / "observe.py"
spec = importlib.util.spec_from_file_location("observe", src)
monitor = importlib.util.module_from_spec(spec)
spec.loader.exec_module(monitor)


class ObservationTest(unittest.TestCase):
    def test_device_uid_lookup(self):
        command = monitor.pid_command("package:tv.danmaku.bili.beta uid:10222\n"
                                      "package:tv.danmaku.bili uid:10593")
        self.assertIn('$1 == 10593 && $3 == "tv.danmaku.bili"', command)
        with self.assertRaises(ValueError):
            monitor.pid_command("package:tv.danmaku.bili.beta uid:10222")

    def test_matches_only_player(self):
        raw = """package=other
            state=PlaybackState {state=PLAYING(3), position=700}
            package=tv.danmaku.bili
            state=PlaybackState {state=PAUSED(2), position=135177}
            package=another
            state=PlaybackState {state=PLAYING(3), position=4210}"""
        self.assertEqual(monitor.media(raw), ("PAUSED", 135177))

    def test_missing_session_is_unknown(self):
        self.assertEqual(monitor.media(""), ("UNREPORTED", None))
        self.assertEqual(monitor.media("package=tv.danmaku.bili\npackage=another\n"
                                       "state=PlaybackState {state=PLAYING(3), position=41}"),
                         ("UNREPORTED", None))

    def test_other_player_not_counted(self):
        for name in ("tv.danmaku.bili.beta", "tv.danmaku.bilix"):
            raw = f"package={name}\nstate=PlaybackState {{state=PLAYING(3), position=41}}"
            self.assertEqual(monitor.media(raw), ("UNREPORTED", None))


class PauseCheckTest(unittest.TestCase):
    view = "UnitedBizDetailsActivity"

    def setUp(self):
        self.check = monitor.PauseCheck(30, 2)
        for s in range(0, 33, 2):
            self.check.observe(s, self.view, "PAUSED", 100000)

    def test_stationary_pause_then_resume_and_fresh_position(self):
        self.check.observe(34, self.view, "PLAYING", 100445)
        self.check.observe(36, self.view, "PLAYING", 100445)
        self.check.observe(38, self.view, "PAUSED", 105780)
        self.check.observe(40, self.view, "PAUSED", 105780)
        self.assertEqual(self.check.finish(), 32)

    def test_unknown_samples_cannot_confirm_hold(self):
        with self.assertRaisesRegex(ValueError, "Missing"):
            self.check.observe(34, self.view, "UNREPORTED", None)

    def test_missing_time_fails(self):
        with self.assertRaisesRegex(ValueError, "Missing"):
            self.check.observe(40, self.view, "PAUSED", 100000)

    def test_page_switch_fails(self):
        with self.assertRaisesRegex(ValueError, "screen"):
            self.check.observe(34, "StoryVideoActivity", "PAUSED", 100000)

    def test_reject_non_player(self):
        with self.assertRaisesRegex(ValueError, "screen"):
            monitor.PauseCheck(20, 1).observe(0, "MainActivity", "PAUSED", 98)

    def test_stale_position_cannot_confirm_resume(self):
        self.check.observe(34, self.view, "PLAYING", 100006)
        self.check.observe(36, self.view, "PLAYING", 100006)
        with self.assertRaisesRegex(ValueError, "progress"):
            self.check.finish()

    def test_seek_does_not_count_as_progress(self):
        self.check.observe(34, self.view, "PLAYING", 100006)
        with self.assertRaisesRegex(ValueError, "jump"):
            self.check.observe(36, self.view, "PAUSED", 211234)

    def test_rewind_fails(self):
        self.check.observe(34, self.view, "PLAYING", 100006)
        self.check.observe(36, self.view, "PLAYING", 104006)
        with self.assertRaisesRegex(ValueError, "jump"):
            self.check.observe(38, self.view, "PAUSED", 100000)

    def test_second_pause_seek_fails(self):
        self.check.observe(34, self.view, "PLAYING", 100006)
        self.check.observe(36, self.view, "PAUSED", 100006)
        with self.assertRaisesRegex(ValueError, "second pause"):
            self.check.observe(38, self.view, "PAUSED", 104000)

    def test_wrong_resume_position_fails(self):
        with self.assertRaisesRegex(ValueError, "away"):
            self.check.observe(34, self.view, "PLAYING", 0)

    def test_requires_initial_pause(self):
        with self.assertRaisesRegex(ValueError, "Start"):
            monitor.PauseCheck(10, 1).observe(0, self.view, "PLAYING", 98)

    def test_seek_while_paused_fails(self):
        with self.assertRaisesRegex(ValueError, "moved"):
            self.check.observe(34, self.view, "PAUSED", 40000)

if __name__ == "__main__":
    unittest.main()
