import csv
import importlib.util
from pathlib import Path
from subprocess import CalledProcessError
import tempfile
import unittest
from unittest.mock import patch

path = Path(__file__).resolve().parents[1] / "scripts" / "mi922-resources.py"
spec = importlib.util.spec_from_file_location("resources", path)
resources = importlib.util.module_from_spec(spec)
spec.loader.exec_module(resources)

HEADER = ["package:tv.danmaku.bili uid:10336", "100", "21238"]
SAMPLE = "14:37:09.990\n21238 1557\n463 793024 283028 32064 2048 4345768\n39 35 0 3\n4"


class ResourceSamplerTest(unittest.TestCase):
    def collect(self, replies, seconds=1):
        with tempfile.TemporaryDirectory() as name:
            folder = Path(name)
            (folder / "trials.csv").touch()
            with patch.object(resources.subprocess, "check_output", side_effect=replies), \
                    patch.object(resources.time, "sleep"):
                resources.collect(["adb"], folder, seconds)
            with (folder / "resources.csv").open() as stream:
                return list(csv.DictReader(stream))

    def test_resource_fields(self):
        row, = self.collect(HEADER + [SAMPLE])
        self.assertEqual(row["ticks"], "1557")
        self.assertEqual(row["threads"], "463")
        self.assertEqual(row["established"], "35")
        self.assertEqual(row["close_wait"], "3")
        self.assertEqual(row["udp"], "4")
        self.assertEqual(row["mem_available_kb"], "4345768")

    def test_process_loss_never_switches_pid(self):
        result = self.collect(HEADER + [SAMPLE, CalledProcessError(2, "test")], 2)
        self.assertEqual([r["pid"] for r in result], ["21238"])

    def test_corrupt_or_missing_fields(self):
        for bad in [SAMPLE.replace("21238", "10000"), SAMPLE[:-2], SAMPLE.replace("463", "?")]:
            with self.assertRaises(ValueError):
                self.collect(HEADER + [bad])

    def test_unavailable_socket_stats_are_not_zero(self):
        with self.assertRaises(CalledProcessError):
            self.collect(HEADER + [CalledProcessError(3, "test")])

    def test_unexpected_device_data(self):
        for replies in [["package:tv.danmaku.bili uid:abc"], [HEADER[0], "250"]]:
            with self.assertRaises(RuntimeError):
                self.collect(replies)
