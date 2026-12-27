"""Exercise the real main-thread updater against a deterministic queue and download service."""
from pathlib import Path
import tempfile
import unittest

from kotlin_jvm import run_kotlin

ROOT = Path(__file__).resolve().parents[1]


class UpdateTest(unittest.TestCase):
    def test_schedule_and_delivery(self):
        source = (ROOT / "src/app/revanced/bilibili/clean/CleanUpdate.kt").read_text(encoding="utf8")
        # Replace the network check and the download confirmation dialog. Leave
        # everything that schedules checks and consumes DownloadManager results.
        code = source[source.index("object CleanUpdate"):source.index("@JvmStatic fun check(")]
        code += """
            var checks = 0
            fun check(host: Activity, manual: Boolean) {
                if (busy.get()) return
                checks++
                CleanPlayback.checked = System.currentTimeMillis()
            }
        """
        code += source[source.index("private fun pollDownload("):]
        stubs = (ROOT / "tests/update/UpdateTest.kt").read_text(encoding="utf8")
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "UpdateTest.kt"
            path.write_text(stubs + "\n" + code, encoding="utf8")
            self.assertIn("Update tests passed", run_kotlin([path], "UpdateTestKt"))
