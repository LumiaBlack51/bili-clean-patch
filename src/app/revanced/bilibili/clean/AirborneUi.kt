package app.revanced.bilibili.clean

import android.app.Activity
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.util.SparseArray
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/** Draw in the host view's overlay: native seek gestures, thumb and layout remain intact. */
class AirborneUi {
    private val bars = WeakHashMap<View, MarkerDrawable>()
    private val seekbars = WeakHashMap<View, Boolean>()
    private val titles = WeakHashMap<TextView, Pair<CharSequence, String>>()
    private val barIds = setOf("bbplayer_halfscreen_seekbar", "bbplayer_fullscreen_seekbar",
        "gemini_halfscreen_seekbar", "player_widget_progressbar",
        "ctrl_seekbar")
    // StorySeekBar is also visible while the rest of the controls are hidden.
    private val storyBars = setOf("story_ctrl_seekbar", "story_landscape_ctrl_seekbar")
    private val names = SparseArray<String>()
    private val visibleBounds = Rect()

    private fun viewName(view: View): String {
        val id = view.id
        if (id == View.NO_ID) return ""
        return names[id] ?: runCatching { view.resources.getResourceEntryName(id) }
            .getOrDefault("").also { names.put(id, it) }
    }

    // SeekBar marks itself pressed while tracking. The host's custom controls
    // may instead delegate tracking to a child. Do not replace their listeners.
    fun isScrubbing(): Boolean {
        fun pressed(view: View): Boolean {
            if (view.isPressed) return true
            if (view is ViewGroup) for (i in 0 until view.childCount) {
                if (pressed(view.getChildAt(i))) return true
            }
            return false
        }
        return seekbars.keys.any { it.isShown && pressed(it) }
    }

    fun clear() {
        seekbars.clear()
        bars.forEach { (view, drawable) -> view.overlay.remove(drawable) }
        bars.clear()
        titles.forEach { (view, value) -> if (view.text.toString() == value.second) view.text = value.first }
        titles.clear()
    }

    /** Only the expanded native controls expose the optional details entry. */
    fun update(host: Activity, marks: List<SkipEngine.Segment>, duration: Long,
               local: Boolean = false): Boolean {
        val root = host.findViewById<ViewGroup>(android.R.id.content) ?: return false
        val enabled = marks.filter { AirborneConfig.mode(host, it.category) != SkipEngine.Mode.DISABLED }
        // Predictions belong only on the timeline, never in the community title.
        val categories = if (local) emptyList() else AirborneConfig.categories.filter { category -> enabled.any { it.category == category.key } }
        val title = categories.firstOrNull()?.title.orEmpty() + if (categories.size > 1) " +${categories.size - 1}" else ""
        var foundTitle = false
        var controlsVisible = false
        fun actuallyVisible(view: View): Boolean {
            if (!view.isShown || view.width == 0 || view.height == 0) return false
            var current: View? = view
            while (current != null) {
                if (current.alpha <= 0.05f) return false
                current = current.parent as? View
            }
            return view.getGlobalVisibleRect(visibleBounds)
        }
        seekbars.clear()
        bars.values.forEach { it.active = false }
        fun visit(view: View) {
            val name = viewName(view)
            // The thin timeline in 9.22.0 has no resource ID.
            val expanded = name in barIds
            if ((expanded || name in storyBars || view.javaClass.name == "hli2") && actuallyVisible(view)) {
                if (expanded || name in storyBars) seekbars[view] = true
                if (expanded) controlsVisible = true
                if (enabled.isNotEmpty() && duration > 0) {
                    val drawable = bars.getOrPut(view) {
                        MarkerDrawable(view).also { view.overlay.add(it) }
                    }
                    drawable.sync(view, enabled, duration, local)
                }
            }
            // In the pinned detail RecyclerView, the first title belongs to the current video.
            if (!foundTitle && name == "title" && view is TextView && view.isShown && view.parent is ViewGroup &&
                (view.parent as ViewGroup).parent is androidx.recyclerview.widget.RecyclerView) {
                foundTitle = true
                val previous = titles[view]
                val original = if (previous != null && view.text.toString() == previous.second) previous.first else view.text
                if (title.isEmpty()) {
                    if (previous != null) view.text = original
                    titles.remove(view)
                } else {
                    val prefix = " $title "
                    val text = SpannableStringBuilder(prefix).apply {
                        setSpan(BackgroundColorSpan(0xff245d37.toInt()), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        setSpan(ForegroundColorSpan(0xffffffff.toInt()), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        setSpan(RelativeSizeSpan(0.75f), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        append(" ").append(original)
                    }
                    if (view.text.toString() != text.toString()) view.text = text
                    titles[view] = original to text.toString()
                }
            }
            if (view is ViewGroup) for (i in 0 until view.childCount) visit(view.getChildAt(i))
        }
        visit(root)
        // Rotation, fullscreen and recycling can replace the seekbar without
        // replacing the Activity. Detach our overlay before the view is reused.
        val iterator = bars.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (!entry.value.active) {
                entry.key.overlay.remove(entry.value)
                iterator.remove()
            }
        }
        return controlsVisible
    }

    private class MarkerDrawable(host: View) : Drawable() {
        private val owner = WeakReference(host)
        private var marks: List<SkipEngine.Segment> = emptyList()
        private var duration = 0L
        private var local = false
        var active = true
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        fun sync(view: View, segments: List<SkipEngine.Segment>, length: Long, prediction: Boolean) {
            active = true
            if (marks == segments && duration == length && local == prediction &&
                bounds.width() == view.width && bounds.height() == view.height) return
            marks = segments
            duration = length
            local = prediction
            setBounds(0, 0, view.width, view.height)
            invalidateSelf()
        }

        override fun draw(canvas: Canvas) {
            val host = owner.get() ?: return
            if (duration <= 0 || host.width <= host.paddingLeft + host.paddingRight) return
            val left = host.paddingLeft.toFloat()
            val width = host.width - host.paddingLeft - host.paddingRight
            val y = (host.height + host.paddingTop - host.paddingBottom) / 2f
            val thickness = (3 * host.resources.displayMetrics.density).coerceAtMost(host.height.toFloat())
            for (s in marks) {
                if (s.action == "full") continue
                val x1 = left + width * (s.start.toFloat() / duration).coerceIn(0f, 1f)
                val x2 = left + width * (s.end.toFloat() / duration).coerceIn(0f, 1f)
                paint.color = AirborneConfig.color(if (local) "sponsor" else s.category)
                canvas.drawRect(x1, y - thickness / 2, (x2.coerceAtLeast(x1 + thickness)).coerceAtMost(left + width), y + thickness / 2, paint)
            }
        }
        override fun setAlpha(alpha: Int) { paint.alpha = alpha }
        override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter }
        @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }
}
