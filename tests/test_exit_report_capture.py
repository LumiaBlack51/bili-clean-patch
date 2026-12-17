import hashlib
import importlib.util
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import Mock, patch

path = Path(__file__).resolve().parents[1] / "scripts" / "capture-exit-report.py"
spec = importlib.util.spec_from_file_location("capture_exit_report", path)
capture = importlib.util.module_from_spec(spec)
spec.loader.exec_module(capture)


class ExitReportTest(unittest.TestCase):
    def test_crash_dumper_pid_does_not_identify_crashing_app(self):
        lines = [
            "pid: 77, tid: 79, name: sample  >>> tv.danmaku.bili <<<",
            "    #00 pc 123456 /system/lib64/libc.so (abort+12)",
            "*** *** *** ***",
            "pid: 42, tid: 43, name: worker  >>> another.app <<<",
            "    #00 pc aabbcc /system/lib64/other.so",
        ]
        device = Mock()
        device.run.return_value = "\n".join("1000.123  900  903 F DEBUG   : " + line for line in lines)
        expected = [{"pid": 77, "tid": 79, "frames": [{"index": 0, "module": "libc.so"}]}]
        self.assertEqual(capture.crash_buffer_frames(device, {77}, 1000000, 1001000), expected)
        self.assertEqual(capture.crash_buffer_frames(device, {900}, 1000000, 1001000), [])
        self.assertEqual(capture.crash_buffer_frames(device, {77}, 1001000, 1002000), [])

    def reply(self, trace):
        rows = [] if trace is None else [{"pid": 77, "timestampMs": 1500, "reasonCode": 5, "trace": trace}]
        data = {"package": capture.HOST, "fromMs": 1000, "untilMs": 2000, "exits": rows}
        return "INSTRUMENTATION_RESULT: report=" + json.dumps(data) + "\nINSTRUMENTATION_CODE: -1"

    @patch.object(capture.time, "sleep")
    def test_retry_keeps_exit_even_if_android_evicts_it(self, sleep):
        device = Mock()
        device.run.side_effect = [self.reply({"state": "not_provided"}), self.reply(None)]
        with tempfile.TemporaryDirectory() as folder:
            report = capture.collect(device, {77}, 1000, 2000, Path(folder))
        self.assertEqual(report["queryAttempts"], 2)
        self.assertEqual(report["exits"][0]["trace"]["state"], "not_provided")

    def test_trace_is_published_only_after_verification(self):
        data = b"test trace payload"
        name = "exit-77-1500.trace"
        remote = "/storage/emulated/0/Android/data/tv.danmaku.bili/files/biliclean-diagnostics/" + name
        for valid in (False, True):
            with self.subTest(valid=valid), tempfile.TemporaryDirectory() as folder:
                device = Mock()
                trace = {"state": "saved", "path": remote, "bytes": len(data),
                         "sha256": hashlib.sha256(data if valid else b"different").hexdigest()}
                def run(*args, **kwargs):
                    if args[0] == "pull":
                        Path(args[2]).write_bytes(data)
                    elif args[:3] == ("shell", "am", "instrument"):
                        return self.reply(trace)
                    return ""
                device.run.side_effect = run
                if valid:
                    report = capture.collect(device, {77}, 1000, 2000, Path(folder))
                    self.assertEqual(report["exits"][0]["trace"]["localFile"], name)
                    self.assertEqual((Path(folder) / name).read_bytes(), data)
                else:
                    with self.assertRaisesRegex(ValueError, "does not match"):
                        capture.collect(device, {77}, 1000, 2000, Path(folder))
                    self.assertEqual(list(Path(folder).iterdir()), [])
                deletes = [call.args for call in device.run.call_args_list if call.args[:2] == ("shell", "rm")]
                self.assertEqual(len(deletes), int(valid))


if __name__ == "__main__":
    unittest.main()
