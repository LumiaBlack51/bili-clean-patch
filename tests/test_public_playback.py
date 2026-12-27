from pathlib import Path
import runpy
import unittest

smoke = runpy.run_path(str(Path(__file__).resolve().parents[1] / "scripts/test-public-playback.py"))


class PlaybackEvidenceTest(unittest.TestCase):
    def setUp(self):
        self.rows = [dict(seconds=t, pid="1000", details=t >= 12, playing=t >= 12,
                          changed_pct=12 if t >= 55 else 0) for t in smoke["SAMPLES"]]

    def test_accepts_delayed_start(self):
        smoke["validate"](self.rows, 3)

    def test_rejects_partial_or_stale_results(self):
        with self.assertRaises(RuntimeError):
            smoke["validate"](self.rows, 0)
        with self.assertRaises(RuntimeError):
            smoke["validate"](self.rows[:-1], 3)
        for change in [dict(pid="1001"), dict(playing=False), dict(details=False)]:
            with self.subTest(change=change), self.assertRaises(RuntimeError):
                smoke["validate"](self.rows[:-1] + [dict(self.rows[-1], **change)], 3)

    def test_rejects_frozen_video(self):
        with self.assertRaises(RuntimeError):
            smoke["validate"]([dict(r, changed_pct=0) for r in self.rows], 3)

    def test_other_media_session_cannot_supply_playing(self):
        target = "package=tv.danmaku.bili\n"
        play = "state=PlaybackState {state=PLAYING(3), position=10}"
        other = "package=other.player\n"
        self.assertFalse(smoke["playing"](target + other + play))
        self.assertTrue(smoke["playing"](other + target + play))
        paused = "state=PlaybackState {state=PAUSED(2), position=2000}\n"
        for suffix in (".hd", ".beta", "_beta"):
            with self.subTest(suffix=suffix):
                session = target + paused + "package=tv.danmaku.bili" + suffix + "\n" + play
                self.assertFalse(smoke["playing"](session))
                self.assertTrue(smoke["playing"](session + "\n  " + target + play))


if __name__ == "__main__":
    unittest.main()
