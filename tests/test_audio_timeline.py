from datetime import datetime
from pathlib import Path
import runpy
import unittest

timeline = runpy.run_path(str(Path(__file__).resolve().parents[1] / "scripts/capture-audio-timeline.py"))


class AudioTimelineTest(unittest.TestCase):
    def report(self, crash, audio):
        return timeline["summarize"](timeline["events"](crash, audio, datetime(2026, 1, 2)))

    def test_before_after_and_redaction(self):
        crash = "01-01 00:00:00.100 1234 4321 F libc    : stack corruption detected (-fstack-protector)"
        audio = """12-31 23:59:58:100 A2DP sink device addr=private now available
01-01 00:00:04:395 BluetoothActiveDeviceChanged for A2DP, device update private -> null
01-01 00:00:30:101 A2DP device addr=private made unavailable"""
        rows = self.report(crash, audio)
        self.assertEqual(rows[0]["nearby_audio"], [
            {"event": "a2dp_available", "offset_ms": -2000},
            {"event": "a2dp_off", "offset_ms": 4295}])
        self.assertNotIn("private", str(rows))

    def test_only_host_audio_tracks(self):
        metrics = "10: {audio.track.1234, (01-01 12:12:16.082), (tv.danmaku.bili, 0, 42), (event#=pause, state=STATE_PAUSED)}"
        crash = "01-01 12:12:16.664 11 12 F libc : stack corruption detected"
        rows = timeline["events"](crash, "", datetime(2026, 1, 2),
                                  metrics + "\n" + metrics.replace("tv.danmaku.bili", "other"))
        self.assertEqual(timeline["summarize"](rows)[0]["nearby_audio"],
                         [{"event": "track_pause", "offset_ms": -582}])

    def test_no_invented_audio_event(self):
        crash = "12-31 23:59:58.001 11 12 F libc : stack corruption detected"
        self.assertEqual(self.report(crash, ""), [
            dict(time="2025-12-31T23:59:58.001", pid=11, tid=12, nearby_audio=[])])
        self.assertEqual(self.report("unrelated", ""), [])


if __name__ == "__main__":
    unittest.main()
