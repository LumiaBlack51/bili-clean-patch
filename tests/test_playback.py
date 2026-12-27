"""Exercise the real Kotlin playback hooks with a deterministic player and UI queue."""
from pathlib import Path
import subprocess
import tempfile
import unittest

from kotlin_jvm import run_kotlin

HERE = Path(__file__).resolve().parent
SOURCE = HERE.parent / "src/app/revanced/bilibili/clean"

STUBS = {
    "androidx.annotation": "annotation class Keep",
    "android": """
        object R {
            object id { const val content = 0 }
            object drawable {
                const val ic_media_previous = 1; const val ic_media_next = 2
                const val ic_media_pause = 3; const val ic_media_play = 4
            }
        }
    """,
    "android.content": """
        open class Context {
            companion object { const val MODE_PRIVATE = 0 }
            val resources = Resources()
            fun getSharedPreferences(name: String, mode: Int) = this
            fun getBoolean(name: String, default: Boolean) = true
            fun edit() = this
            fun putBoolean(key: String, value: Boolean) = this
            fun apply() {}
        }
        class Resources {
            val displayMetrics get() = this
            val density = 1f
            fun getResourceEntryName(id: Int) = when (id) {
                1 -> "control_container"; 2 -> "gemini_halfscreen_seekbar"; else -> ""
            }
        }
    """,
    "android.app": """
        import android.content.Context
        import android.view.ViewGroup
        open class Dialog(val context: Context) {
            var dismissed = false
            fun dismiss() { dismissed = true }
        }
        class Activity : Context() {
            val window get() = this
            val decorView = ViewGroup(this)
            val isFinishing = false; val isDestroyed = false
            val isInMultiWindowMode = false; val isInPictureInPictureMode = false
            fun hasWindowFocus() = true
            fun <T> findViewById(id: Int): T? = decorView as? T
            var finishes = 0
            fun finishAffinity() { finishes++ }
            fun finish() { finishes++ }
        }
    """,
    "android.graphics": """
        object Color { const val WHITE = 0; const val BLACK = 1 }
        class Rect(var left: Int = 0, var right: Int = 0, var top: Int = 0, var bottom: Int = 0) {
            val isEmpty get() = left >= right || top >= bottom
            fun offset(x: Int, y: Int) { left += x; right += x; top += y; bottom += y }
            fun width() = right-left
            fun height() = bottom-top
            fun exactCenterX() = (left+right) / 2f
            fun exactCenterY() = (top+bottom) / 2f
        }
        class ColorFilter
        object PixelFormat { const val TRANSLUCENT = 0 }
        class Path { fun reset() {}; fun moveTo(x: Float,y: Float) {}; fun lineTo(x: Float,y: Float) {}; fun close() {} }
        class Paint(flags: Int) {
            companion object { const val ANTI_ALIAS_FLAG = 0 }
            enum class Align { CENTER }
            var color = 0; var alpha = 0; var textAlign = Align.CENTER; var textSize = 0f; var isFakeBoldText = false
            fun setShadowLayer(r: Float, x: Float, y: Float, c: Int) {}; fun clearShadowLayer() {}
        }
        class Canvas {
            fun save() = 0; fun clipRect(r: Rect) {}; fun drawOval(vararg args: Any) {}
            fun drawPath(t: Path, p: Paint) {}; fun drawText(vararg args: Any) {}; fun restoreToCount(n: Int) {}
        }
    """,
    "android.graphics.drawable": """
        import android.graphics.*
        class GradientDrawable { fun setColor(rgb: Int) {}; var cornerRadius = 0f }
        abstract class Drawable {
            var bounds = Rect()
            fun setBounds(l: Int,t: Int,r: Int,b: Int) { bounds = Rect(l,r,t,b) }
            fun invalidateSelf() {}
            abstract fun draw(canvas: Canvas)
            abstract fun setAlpha(alpha: Int)
            abstract fun setColorFilter(colorFilter: ColorFilter?)
            abstract fun getOpacity(): Int
        }
    """,
    "android.os": """
        object Build { object VERSION { const val SDK_INT = 35 } }
        object Looper { fun myLooper() = this; fun getMainLooper() = this }
        object SystemClock { var now = 0L; fun uptimeMillis() = now; fun elapsedRealtime() = now }
        object Process { const val THREAD_PRIORITY_BACKGROUND = 0; fun setThreadPriority(p: Int) {} }
        class Handler(looper: Looper) {
            companion object { val queue = ArrayDeque<Runnable>() }
            fun post(r: Runnable) { queue.add(r) }
            fun postDelayed(r: Runnable, ms: Long) {}
            fun removeCallbacks(r: Runnable) {}
        }
    """,
    "android.util": """
        typealias SparseArray<T> = HashMap<Int, T>
        object Log { fun i(vararg args: Any) {}; fun w(vararg args: Any) {} }
    """,
    "android.system": """
        object Os { fun readlink(path: String) = "" }
        object OsConstants { const val ENOENT = 2 }
        class ErrnoException(val errno: Int) : Exception()
    """,
    "android.view": """
        import android.content.Context
        object Gravity { const val CENTER = 0 }
        object HapticFeedbackConstants { const val SEGMENT_TICK = 1; const val CLOCK_TICK = 2 }
        class MotionEvent(val rawX: Float, val rawY: Float)
        open class View(val context: Context) {
            companion object { const val VISIBLE = 0; const val GONE = 8; const val NO_ID = -1 }
            object MeasureSpec { const val UNSPECIFIED = 0 }
            var id = NO_ID; var visibility = VISIBLE; var alpha = 1f; var isEnabled = true
            var x = 0f; var y = 0f; var left = 0; var width = 1000; var height = 500; var clip = 1000
            val measuredWidth = 0; val measuredHeight = 0
            var tag = ""; var contentDescription = ""; var background: Any? = null
            val resources = context.resources
            var parent: Any? = null
            val rootView: View get() = (parent as? View)?.rootView ?: this
            val isAttachedToWindow = true
            val isShown get() = visibility == VISIBLE
            fun getGlobalVisibleRect(r: android.graphics.Rect): Boolean {
                r.left = left; r.right = minOf(left + width, clip); r.bottom = height
                return !r.isEmpty
            }
            fun getLocationOnScreen(p: IntArray) { p[0] = left+80; p[1] = 50 }
            var ticks = 0
            fun performHapticFeedback(type: Int) { ticks++ }
            fun measure(w: Int, h: Int) {}
            var click: (() -> Unit)? = null
            fun setOnClickListener(f: () -> Unit) { click = f }
            val overlay = mutableListOf<Any>()
            interface OnAttachStateChangeListener { fun onViewAttachedToWindow(view: View); fun onViewDetachedFromWindow(view: View) }
            interface OnLayoutChangeListener { fun onLayoutChange(view: View, left: Int, top: Int, right: Int, bottom: Int,
                oldLeft: Int, oldTop: Int, oldRight: Int, oldBottom: Int) }
            fun addOnAttachStateChangeListener(l: OnAttachStateChangeListener) {}
            fun removeOnAttachStateChangeListener(l: OnAttachStateChangeListener) {}
            fun addOnLayoutChangeListener(l: OnLayoutChangeListener) {}
            fun removeOnLayoutChangeListener(l: OnLayoutChangeListener) {}
        }
        open class ViewGroup(context: Context): View(context) {
            val children = mutableListOf<View>()
            val childCount get() = children.size
            fun getChildAt(i: Int) = children[i]
            fun addView(v: View, layout: Any? = null) { children.add(v); v.parent = this }
            fun removeView(v: View?) { if (v != null) { children.remove(v); v.parent = null } }
        }
    """,
    "android.widget": """
        import android.view.*
        import android.content.Context
        class FrameLayout { class LayoutParams(w: Int, h: Int) }
        class LinearLayout(c: Context): ViewGroup(c) {
            companion object { const val HORIZONTAL = 0; const val VERTICAL = 1 }
            var gravity = 0; var orientation = 0
            class LayoutParams(w: Int, h: Int, weight: Float = 0f) { fun setMargins(vararg args: Int) {} }
        }
        class ImageButton(c: Context): View(c) { fun setImageResource(id: Int) {}; fun setColorFilter(color: Int) {} }
        class TextView(c: Context): View(c) {
            var text = ""; var textSize = 0f; var gravity = 0; var minHeight = 0; fun setTextColor(c: Int) {}
        }
        object Toast {
            const val LENGTH_LONG = 1; const val LENGTH_SHORT = 0
            var last = ""
            fun makeText(c: Context, message: String, length: Int): Toast { last = message; return this }
            fun show() {}
        }
    """,
    "kotlinx.coroutines.flow": "class MutableStateFlow(value: String)",
    "tv.danmaku.ijk.media.player": """
        class IMediaPlayer {
            var currentPosition = 120_000L; var duration = 300_000L; val isPlaying = false
            var delayed = true; var fail = false
            val seeks = mutableListOf<Long>()
            fun seekTo(target: Long) {
                check(!fail)
                seeks += target
                if (!delayed) currentPosition = target
            }
        }
    """,
    "com.bilibili.app.comm.timing.ui": "class TimingReminderSelectDialog { class b(val a: Long) }",
    "app.revanced.bilibili.utils": "object Utils { fun getContext() = android.content.Context() }",
    "app.revanced.bilibili.patches.main": """
        object ApplicationDelegate {
            val host = android.app.Activity()
            fun getTopActivity(): android.app.Activity? = host
        }
    """,
}


class PlaybackTests(unittest.TestCase):
    def test_playback_hooks(self):
        with tempfile.TemporaryDirectory() as folder:
            subprocess.run(["javac", "-encoding", "UTF-8", "-d", folder,
                            SOURCE / "PlaybackPressure.java"], check=True)
            sources = [SOURCE / "CleanPlayback.kt", SOURCE / "CleanSeekFeedback.kt", HERE / "PlaybackTest.kt"]
            for package, body in STUBS.items():
                path = Path(folder, package + ".kt")
                path.write_text(f'@file:Suppress("UNUSED_PARAMETER", "UNCHECKED_CAST")\npackage {package}\n{body}',
                                encoding="utf8")
                sources.append(path)
            out = run_kotlin(sources, "app.revanced.bilibili.clean.PlaybackTestKt", [folder])
            self.assertIn("Playback hooks passed", out)
