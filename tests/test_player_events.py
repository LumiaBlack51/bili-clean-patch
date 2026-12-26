import importlib.util
from pathlib import Path
import unittest

src = Path(__file__).resolve().parents[1] / "scripts" / "capture-player-events.py"
spec = importlib.util.spec_from_file_location("player_events", src)
monitor = importlib.util.module_from_spec(spec)
spec.loader.exec_module(monitor)


class EventTest(unittest.TestCase):
    def test_story_pressure_counts_only(self):
        prefix = "12-25 10:59:13.891 123 456 I BiliClean: "
        sample = "story pressure count=972 low=972 confirm=973 textures=-1 window=1 gc=false after=-1"
        request = "story pressure count=1222 low=1024 confirm=1009 textures=-1 window=0 gc=true after=914"
        pause = "paused playback: requested cleanup under FD pressure"
        log = "\n".join(prefix + s for s in (sample, sample + " private", request, pause))
        rows = monitor.events(log, "", "")
        self.assertEqual([r["event"] for r in rows],
                         ["story_pressure", "story_pressure", "paused_gc_requested"])
        self.assertEqual(rows[0], dict(clock="12-25 10:59:13.891", pid=123, event="story_pressure",
                                       fd_count=972, low=972, confirm=973, textures=None,
                                       preload_window=1, gc_requested=False, low_after=None))
        self.assertTrue(rows[1]["gc_requested"])
        self.assertEqual(rows[1]["preload_window"], 0)
        self.assertEqual(rows[1]["low_after"], 914)
        self.assertNotIn("private", str(rows))

    def test_story_rotation_and_polling(self):
        system = """12-20 08:31:35.453 774 1905 I wm_set_requested_orientation: [0,tv.danmaku.bili/com.bilibili.video.story.StoryVideoActivity]
12-20 08:31:36.000 774 1905 I wm_set_requested_orientation: [1,tv.danmaku.bili.fake/com.bilibili.video.story.StoryVideoActivity]
12-20 08:31:36.001 774 1905 I wm_set_requested_orientation: [1,tv.danmaku.bili/.PrivateActivity]"""
        app = """12-20 08:31:45.199 10655 10655 I BiliClean: playback idle; timed media reads suspended
12-20 08:31:45.200 10655 10655 I BiliClean: markers video=private
12-20 08:31:48.458 10655 10655 I BiliClean: playback idle ended ms=3259"""
        rows = monitor.events(app, system, "")
        self.assertEqual(rows[0], dict(clock="12-20 08:31:35.453", page="StoryVideoActivity",
                                       event="orientation_request", orientation="landscape"))
        self.assertEqual([r["event"] for r in rows[1:]], ["polling_idle", "polling_active"])
        self.assertNotIn("private", str(rows).lower())

    def test_route_and_details(self):
        app = """12-21 13:26:34.426 24296 24296 I CleanRoute: Requested details
12-21 13:26:34.781 24296 24296 I CleanRoute: Details resumed
12-21 13:26:35.847 24296 24296 I CleanRoute: Requested details fullscreen
12-21 13:26:35.848 24296 24296 I CleanRoute: Unexpected private data"""
        system = "12-21 13:26:35.597 2829 4532 I wm_set_requested_orientation: [0,tv.danmaku.bili/com.bilibili.ship.theseus.detail.UnitedBizDetailsActivity]"
        result = monitor.events(app, system, "")
        self.assertEqual([r["event"] for r in result], ["details_requested", "details_resumed",
                         "orientation_request", "details_fullscreen_requested"])
        self.assertEqual(result[2]["page"], "UnitedBizDetailsActivity")
        self.assertNotIn("private", str(result))

    def test_app_log_redaction(self):
        raw = """12-20 11:39:18.349 24983 7350 F libc    : stack corruption detected (-fstack-protector)
12-20 11:39:18.325 24983 24983 I BiliClean: seek-request video=redacted automatic=true
12-20 11:39:18.330 24983 24983 I BiliClean: seek-request video=redacted automatic=false"""
        result = monitor.events(raw, "", "")
        self.assertEqual([r["event"] for r in result], ["auto_seek", "stack_check"])
        self.assertEqual(result[1]["tid"], 7350)
        self.assertNotIn("redacted", str(result))

    def test_android_events(self):
        raw = """12-20 03:20:07.070 750 5869 I am_anr  : [0,5006,tv.danmaku.bili,88,private]
12-20 03:20:07.072 750 5869 I am_anr  : [0,5007,tv.danmaku.bili:web,88,private]
12-20 03:20:07.075 750 780 I am_proc_start: [0,5010,10593,tv.danmaku.bili,private]
12-20 03:20:07.076 750 780 I am_proc_start: [0,5011,10594,tv.danmaku.bili.fake,private]"""
        result = monitor.events("", raw, "")
        self.assertEqual([r["pid"] for r in result], [5006, 5010])
        self.assertNotIn("private", str(result))

    def test_native_crash_with_unknown_event_pid(self):
        system = "12-20 16:46:54.876 2829 24296 I am_crash: [2829,0,tv.danmaku.bili,123,Native crash,Aborted,unknown,0,0]"
        exits = """ApplicationExitInfo #0:
          timestamp=2026-12-20 16:46:54.886 pid=25084 realUid=10336
          process=tv.danmaku.bili reason=5 (APP CRASH(NATIVE)) subreason=0 (UNKNOWN) status=6"""
        rows = monitor.events("", system, exits)
        self.assertEqual(rows, [
            dict(clock="12-20 16:46:54.876", event="am_crash", pid=None),
            dict(clock="12-20 16:46:54.886", event="exit_info", pid=25084,
                 reason="APP CRASH(NATIVE)", status=6)
        ])

    def test_exit_info_without_tombstone(self):
        raw = """ApplicationExitInfo #0:
          timestamp=2026-12-20 11:39:19.799 pid=24983 realUid=10335
          process=tv.danmaku.bili reason=2 (SIGNALED) subreason=0 (UNKNOWN) status=6
        ApplicationExitInfo #1:
          timestamp=2026-12-20 11:38:43.960 pid=22251 realUid=10335
          process=tv.danmaku.bili:web reason=16 (PACKAGE UPDATED) subreason=0 (UNKNOWN) status=0"""
        self.assertEqual(monitor.events("", "", raw), [
            dict(clock="12-20 11:39:19.799", pid=24983, event="exit_info", reason="SIGNALED", status=6)
        ])


if __name__ == "__main__":
    unittest.main()
