"""Exercise the production poller and playback proxy with a deterministic clock and offline replies."""
from pathlib import Path
import subprocess
import tempfile
import unittest

from kotlin_jvm import run_kotlin

ROOT = Path(__file__).resolve().parents[1]
SRC = ROOT / "src/app/revanced/bilibili/clean"
STUBS = {
    "android": "object R { object id { const val content = 1 } }",
    "androidx.annotation": "annotation class Keep",
    "android.os": """
        object Looper { fun getMainLooper() = this }
        object SystemClock {
            var now = 1000L
            fun uptimeMillis() = now
            fun elapsedRealtime() = now
        }
        class Handler(l: Looper) {
            companion object {
                var next: Runnable? = null
                fun tick(ms: Long = 200) {
                    SystemClock.now += ms
                    val r = checkNotNull(next) { "no tick scheduled" }
                    next = null
                    r.run()
                }
            }
            fun post(work: () -> Unit) { work() }
            fun postDelayed(r: Runnable, delay: Long) { if (delay < 10000) next = r }
            fun removeCallbacks(r: Runnable) { if (r === next) next = null }
        }
    """,
    "android.util": """
        object Log {
            fun i(tag: String, message: String) {}
            fun w(tag: String, message: String) { error(message) }
        }
    """,
    "android.content": """
        open class Context {
            companion object { const val MODE_PRIVATE = 0 }
            val applicationContext get() = this
            private val prefs = Prefs()
            fun getSharedPreferences(name: String, mode: Int) = prefs
            fun <T> getSystemService(type: Class<T>): T? = null
        }
        class Prefs {
            val entries = mutableMapOf<String, String>()
            fun getString(k: String, fallback: String?) = entries[k] ?: fallback
            fun edit() = this
            fun putString(k: String, v: String) = apply { entries[k] = v }
            fun apply() {}
        }
    """,
    "android.app": """
        open class Activity : android.content.Context() {
            var isDestroyed = false
            var isFinishing = false
            val resources = Resources()
            class Resources { val displayMetrics get() = this; val density = 1f }
            val root = android.view.ViewGroup()
            fun <T> findViewById(id: Int): T? = root as T
        }
        class AlertDialog {
            class Builder(a: Activity) {
                fun setTitle(t: String) = this
                fun setMessage(t: String) = this
                fun setNegativeButton(t: String, f: Any?) = this
                fun setNeutralButton(t: String, f: (Any, Int) -> Unit) = this
                fun setPositiveButton(t: String, f: (Any, Int) -> Unit) = this
                fun setItems(t: Array<String>, f: (Any, Int) -> Unit) = this
                fun show() {}
            }
        }
    """,
    "android.media": """
        class AudioDeviceInfo { val isSink = true }
        open class AudioDeviceCallback { open fun onAudioDevicesRemoved(devices: Array<out AudioDeviceInfo>) {} }
        class AudioManager {
            fun registerAudioDeviceCallback(c: AudioDeviceCallback, h: android.os.Handler) {}
            fun unregisterAudioDeviceCallback(c: AudioDeviceCallback) {}
        }
    """,
    "android.view": """
        import android.widget.TextView
        object Gravity { const val TOP = 1; const val END = 2 }
        object View { const val GONE = 8; const val VISIBLE = 0 }
        class ViewGroup {
            val children = mutableListOf<TextView>()
            val childCount get() = children.size
            fun addView(v: TextView, p: Any) { v.parent = this; children += v }
            fun removeView(v: TextView?) { children.remove(v) }
            fun getChildAt(i: Int) = children[i]
        }
    """,
    "android.widget": """
        class TextView(a: android.app.Activity) {
            var visibility = 0
            var parent: Any? = null
            var text = ""
            var elevation = 0f
            var textSize = 0f
            var click: (() -> Unit)? = null
            fun setTextColor(color: Int) {}
            fun setBackgroundColor(color: Int) {}
            fun setPadding(vararg p: Int) {}
            fun bringToFront() {}
            fun setOnClickListener(f: (() -> Unit)?) { click = f }
        }
        class FrameLayout { class LayoutParams(w: Int, h: Int, gravity: Int) { var topMargin = 0 } }
        object Toast {
            const val LENGTH_SHORT = 0
            fun makeText(a: Any, t: String, d: Int) = this
            fun show() {}
        }
    """,
    "app.revanced.bilibili.patches.main": """
        object ApplicationDelegate {
            var top: android.app.Activity? = null
            fun getTopActivity() = top
        }
    """,
    "app.revanced.bilibili.settings": """
        object Settings {
            var local = true
            fun CleanAirborne() = true
            fun CleanLocalSponsor() = local
            fun CleanAutoSkip() = true
            fun CleanNotice() = false
        }
    """,
    "app.revanced.bilibili.utils": 'fun av2bv(aid: Long) = "BV$aid"',
    "com.bapis.bilibili.playershared": "enum class BizType { BIZ_TYPE_UGC }",
    "com.bapis.bilibili.app.playerunite.v1": """
        class PlayViewUniteReq
        class PlayViewUniteReply(val aid: Long, val cid: Long) {
            val playArc get() = this
            val videoType = com.bapis.bilibili.playershared.BizType.BIZ_TYPE_UGC
            val vodInfo get() = this
            val dashAudioList get() = listOf(this)
            val bandwidth = 100
            val baseUrl = "https://test.invalid/audio"
            val backupUrlList = emptyList<String>()
        }
    """,
    "com.bilibili.lib.moss.api": """
        import com.bapis.bilibili.app.playerunite.v1.PlayViewUniteReply
        interface MossResponseHandler {
            fun onNext(reply: PlayViewUniteReply)
            fun onNextForAck(reply: PlayViewUniteReply)
            fun onCompleted()
            fun onError()
        }
    """,
    "tv.danmaku.ijk.media.player": """
        class IMediaPlayer {
            var isPlaying = true
            var currentPosition = 0L
            val duration: Long get() { check(isPlaying); return 120000L }
            val requests = mutableListOf<Long>()
            fun seekTo(ms: Long) { requests += ms; currentPosition = ms }
        }
    """,
}


class AirborneRuntimeTest(unittest.TestCase):
    def test_playback_and_replies(self):
        with tempfile.TemporaryDirectory() as folder:
            tmp = Path(folder)
            java = ["SkipEngine", "AirborneSources", "LocalAnalysisGate", "PlaybackGate", "ReplayGate"]
            subprocess.run(["javac", "-encoding", "UTF-8", "-d", tmp,
                            *(SRC / f"{name}.java" for name in java)], check=True)
            prefix = '@file:Suppress("UNUSED_PARAMETER", "UNCHECKED_CAST")\n'
            for n, (pkg, code) in enumerate(STUBS.items()):
                (tmp / f"Stub{n}.kt").write_text(f"{prefix}package {pkg}\n{code}", encoding="utf8")
            # Replace only HTTP I/O and the network executor. Production source selection,
            # async guards, lifecycle hooks, controls and playback policy run unmodified.
            runtime = (SRC / "CleanRuntime.kt").read_text(encoding="utf8")
            runtime = runtime.replace("import org.json.JSONArray", "")
            runtime = runtime.replace("Executors.newSingleThreadExecutor()", "Offline")
            start = runtime.index("private fun readSegments(")
            end = runtime.index("private fun showMarker(", start)
            runtime = runtime[:start] + runtime[start:runtime.index("{", start)] + "= Offline.read(host)\n" + runtime[end:]
            (tmp / "CleanRuntime.kt").write_text(prefix + runtime, encoding="utf8")
            sources = [*tmp.glob("*.kt"), SRC / "AirborneConfig.kt", SRC / "CleanMetadata.kt",
                       ROOT / "tests/AirborneRuntimeTest.kt"]
            output = run_kotlin(sources, "app.revanced.bilibili.clean.AirborneRuntimeTestKt", (tmp,))
            self.assertIn("PASS", output)
