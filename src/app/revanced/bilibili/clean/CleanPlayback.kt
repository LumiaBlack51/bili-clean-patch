package app.revanced.bilibili.clean

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.SparseArray
import android.util.Log
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.Keep
import app.revanced.bilibili.patches.main.ApplicationDelegate
import app.revanced.bilibili.utils.Utils
import tv.danmaku.ijk.media.player.IMediaPlayer
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlinx.coroutines.flow.MutableStateFlow

/** Adapter for the pinned 9.22.0 host. No touch overlay covers the progress/volume gestures. */
@Keep
object CleanPlayback {
    private val main = Handler(Looper.getMainLooper())
    private val containers = WeakHashMap<Any, WeakReference<Any>>()
    private var core = WeakReference<Any>(null)
    private var media = WeakReference<IMediaPlayer>(null)
    private var owner = WeakReference<Activity>(null)
    private const val PORTRAIT = "com.bilibili.video.story.StoryTransparentActivity"
    private var previousDetail = WeakReference<Activity>(null)
    private var transferredPlayer = WeakReference<IMediaPlayer>(null)
    private var transferredIdentity: Pair<Long, Long>? = null
    private var controls: LinearLayout? = null
    private val seekFeedback = CleanSeekFeedback()
    private var armed = false
    private var armedIdentity: Pair<Long, Long>? = null
    private var armedCore = WeakReference<Any>(null)
    private var armedMedia = WeakReference<IMediaPlayer>(null)
    private var armedOwner = WeakReference<Activity>(null)
    fun prefs() = Utils.getContext().getSharedPreferences("biliclean_playback", Context.MODE_PRIVATE)
    private const val STORY_DETAILS_FULLSCREEN = "story_details_fullscreen"
    @JvmStatic fun storyDetailsFullscreen() = prefs().getBoolean(STORY_DETAILS_FULLSCREEN, true)
    fun setStoryDetailsFullscreen(enabled: Boolean) {
        prefs().edit().putBoolean(STORY_DETAILS_FULLSCREEN, enabled).apply()
    }
    @JvmStatic fun enabled() = prefs().getBoolean("youtube_gestures", false)
    @JvmStatic fun setEnabled(value: Boolean) {
        prefs().edit().putBoolean("youtube_gestures", value).apply()
        if (!value) seekFeedback.clear()
    }
    internal fun field(obj: Any, name: String): Any? = obj.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(obj)
    internal fun invoke(obj: Any, name: String, vararg args: Any?): Any? {
        val method = obj.javaClass.methods.first { it.name == name && it.parameterTypes.size == args.size }
        method.isAccessible = true
        return method.invoke(obj, *args)
    }
    @JvmStatic fun bind(container: Any) {
        runCatching { invoke(container, "getPlayerCoreService")?.let {
            val delegate = if (it.javaClass.name.startsWith("com.bilibili.ship.theseus.united.player.oldway.playercontainer.TheseusPlayerContainerProvider")) field(it, "a") ?: it else it
            containers[delegate] = WeakReference(container)
        } }
            .onFailure { Log.w("BiliClean", "Playback container unavailable", it) }
    }
    private fun attachedHost(box: Any): Activity? {
        val top = ApplicationDelegate.getTopActivity() ?: return null
        val view = runCatching {
            val render = invoke(box, "getRenderContainerService") ?: return null
            val panel = invoke(render, "getPanelContainer") ?: return null
            invoke(panel, "getView") as? View
        }.getOrNull() ?: return null
        return top.takeIf { view.isAttachedToWindow && view.rootView === top.window.decorView }
    }
    /** Story -> details can transfer a prepared player without repeating onPrepared. */
    @JvmStatic fun clock(callback: Any, player: IMediaPlayer?) {
        // The host also emits synthetic clock ticks with a null media argument.
        if (player == null) return
        if (Looper.myLooper() != Looper.getMainLooper()) { main.post { clock(callback, player) }; return }
        runCatching {
            val host = ApplicationDelegate.getTopActivity() ?: return
            if (!CleanRuntime.inForeground(host) || host.isFinishing || host.isDestroyed) return
            val activeCore = field(callback, "a") ?: return
            if (core.get() === activeCore && media.get() === player && owner.get() === host &&
                CleanRuntime.boundTo(host, player)) {
                CleanRuntime.signal(player)
                checkPlaying(host, player)
                return
            }
            attach(activeCore, player)
        }.onFailure { Log.w("BiliClean", "Playback transfer failed", it) }
    }
    private fun attach(activeCore: Any, player: IMediaPlayer) {
        val box = containers[activeCore]?.get()?.takeIf { attachedHost(it) != null }
            ?: field(activeCore, "a")?.takeIf { attachedHost(it) != null } ?: return
        val host = attachedHost(box) ?: return
        if (core.get() === activeCore && media.get() === player && owner.get() === host) {
            if (!CleanRuntime.boundTo(host, player)) CleanRuntime.onPrepared(player)
            return
        }
        val previous = owner.get()
        if (previous != null && previous !== host && media.get() === player &&
            host.javaClass.name == PORTRAIT && CleanMetadata.transfer(previous, host)) {
            previousDetail = WeakReference(previous)
            transferredPlayer = WeakReference(player)
            transferredIdentity = CleanMetadata.current(host)
            Log.i("BiliClean", "timeline transferred to portrait")
        }
        if (armed) {
            val nextIdentity = CleanMetadata.current(host)
            if (armedCore.get() === activeCore && armedMedia.get() === player &&
                (armedIdentity == null || nextIdentity == null || armedIdentity == nextIdentity)) {
                // The same prepared player can move between details Activities.
                armedOwner = WeakReference(host)
                if (nextIdentity != null) armedIdentity = nextIdentity
            } else cancelEndTimer()
        }
        cancelPressureCheck()
        containers[activeCore] = WeakReference(box)
        core = WeakReference(activeCore); media = WeakReference(player); owner = WeakReference(host)
        CleanRuntime.onPrepared(player)
        Log.i("BiliClean", "playback attached to ${host.javaClass.simpleName}")
    }
    @JvmStatic fun resumed(host: Activity) {
        CleanStoryLandscape.resumed(host)
        CleanRuntime.resumed(host)
        // A paused transferred player has no clock callbacks. Wait briefly for its view to attach.
        val reference = WeakReference(host)
        fun retry(attempt: Int) {
            main.postDelayed({
                val top = reference.get()
                if (top != null && !top.isDestroyed && !top.isFinishing && CleanRuntime.inForeground(top)) {
                    if (ApplicationDelegate.getTopActivity() !== top) {
                        if (attempt < 12) retry(attempt + 1)
                        return@postDelayed
                    }
                    runCatching { core.get()?.let { c -> media.get()?.let { attach(c, it) } } }
                        .onFailure { Log.w("BiliClean", "Paused playback transfer failed", it) }
                    // Returning from portrait can leave the renderer temporarily detached.
                    val transferred = transferredPlayer.get()
                    if (previousDetail.get() === top && transferred != null && media.get() === transferred &&
                        transferredIdentity != null && CleanMetadata.current(top) == transferredIdentity) {
                        if (owner.get() !== top && (owner.get() == null || owner.get()?.javaClass?.name == PORTRAIT)) {
                            owner = WeakReference(top)
                            CleanRuntime.onPrepared(transferred)
                            Log.i("BiliClean", "timeline returned to details")
                        }
                        previousDetail.clear()
                        transferredPlayer.clear()
                        transferredIdentity = null
                    }
                    if (owner.get() !== top && attempt < 12) retry(attempt + 1)
                }
            }, 250)
        }
        retry(0)
    }
    @JvmStatic fun prepared(callback: Any, player: IMediaPlayer) {
        if (Looper.myLooper() != Looper.getMainLooper()) { main.post { prepared(callback, player) }; return }
        runCatching {
            val activeCore = field(callback, "a") ?: return
            field(activeCore, "a")?.let { containers[activeCore] = WeakReference(it) }
            core = WeakReference(activeCore); media = WeakReference(player)
            owner = WeakReference(ApplicationDelegate.getTopActivity())
            // A timer belongs to the selected video, never a subsequently selected episode.
            val activity = owner.get()
            if (armed) {
                val nextIdentity = activity?.let(CleanMetadata::current)
                if (armedCore.get() === activeCore && armedMedia.get() === player &&
                    (armedIdentity == null || nextIdentity == null || armedIdentity == nextIdentity)) {
                    if (activity != null) armedOwner = WeakReference(activity)
                } else if (armedIdentity != null && nextIdentity == armedIdentity) {
                    armedCore = WeakReference(activeCore); armedMedia = WeakReference(player)
                    if (activity != null) armedOwner = WeakReference(activity)
                } else cancelEndTimer()
            }
        }.onFailure { Log.w("BiliClean", "Playback binding failed", it) }
    }
    fun owns(host: Activity, player: IMediaPlayer) = owner.get() === host && media.get() === player
    private fun container() = core.get()?.let { containers[it]?.get() }
    private fun director() = container()?.let { container ->
        runCatching { invoke(container, "getPlayDirectorServiceV3")?.let { invoke(it, "a") } }.getOrNull()
            ?: runCatching { invoke(container, "getVideoPlayDirectorService") }.getOrNull()
    }
    private fun modernDirector(value: Any) = value.javaClass.methods.any { it.name == "switchToNext" }
    private fun navigate(previous: Boolean) {
        val nav = director() ?: return
        cancelEndTimer()
        invoke(nav, if (modernDirector(nav)) {
            if (previous) "switchToPrevious" else "switchToNext"
        } else { if (previous) "playPrevious" else "playNext" }, false)
    }
    private fun controller() = container()?.let { invoke(it, "getPlayerCoreService") }
    private fun activeOwner(): Activity? = owner.get()?.takeIf { !it.isFinishing && !it.isDestroyed }
    private val names = SparseArray<String>()
    private val seekIds = setOf("gemini_halfscreen_seekbar", "bbplayer_halfscreen_seekbar",
        "bbplayer_fullscreen_seekbar", "player_widget_progressbar", "ctrl_seekbar")

    // The host recycles Story pages. Cache resource names only, never the views.
    private fun surface(root: View, requireSeekBar: Boolean): View? {
        var panel: View? = null
        var expanded = !requireSeekBar
        fun visit(view: View) {
            if (view.visibility != View.VISIBLE || view.alpha <= .05f) return
            val id = view.id
            if (id != View.NO_ID) {
                val name = names[id] ?: runCatching { view.resources.getResourceEntryName(id) }
                    .getOrDefault("").also { names.put(id, it) }
                if (name == "control_container" && panel == null && screenBounds(view) != null) panel = view
                if (!expanded && name in seekIds && visible(view) && screenBounds(view) != null) expanded = true
            }
            if (view is ViewGroup) for (i in 0 until view.childCount) {
                if (panel != null && expanded) break
                visit(view.getChildAt(i))
            }
        }
        visit(root)
        return panel.takeIf { expanded }
    }
    private fun visible(view: View?): Boolean {
        var current = view ?: return false
        if (!current.isShown || current.width == 0 || current.height == 0) return false
        while (true) { if (current.alpha <= .05f) return false; current = current.parent as? View ?: return true }
    }
    private fun screenBounds(view: View): Rect? {
        if (!view.getGlobalVisibleRect(Rect())) return null
        val point = IntArray(2); view.getLocationOnScreen(point)
        return Rect(point[0], point[1], point[0] + view.width, point[1] + view.height)
    }
    @Keep @JvmStatic fun hostSeek(source: Any, target: Int) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { hostSeek(source, target) }
            return
        }
        if (core.get() === source) {
            cancelPressureCheck()
            media.get()?.let { CleanRuntime.viewerSeek(it, target.toLong()) }
        }
    }

    @JvmStatic fun doubleTap(event: MotionEvent): Boolean {
        if (!enabled()) return false
        val host = activeOwner() ?: return false
        if (!CleanRuntime.canAccess(host, media.get())) return false
        val surface = surface(host.window.decorView, false) ?: return false
        val bounds = screenBounds(surface) ?: return false
        // Raw coordinates remain correct in portrait, landscape and inset video layouts.
        if (!bounds.contains(event.rawX.toInt(), event.rawY.toInt())) return false
        val fraction = (event.rawX - bounds.left) / bounds.width()
        val delta = when { fraction < .4f -> -10_000L; fraction > .6f -> 10_000L; else -> 0L }
        if (delta != 0L) runCatching {
            media.get()?.let { player ->
                if (player.duration > 0) {
                    val position = player.currentPosition
                    val target = (position + delta).coerceIn(0, (player.duration - 1).coerceAtLeast(0))
                    if (target != position) {
                        player.seekTo(target)
                        CleanRuntime.viewerSeek(player, target)
                        // One short tick per accepted seek, honoring system/view haptic settings.
                        // Missing hardware or a haptic failure must not affect playback.
                        runCatching {
                            surface.performHapticFeedback(if (Build.VERSION.SDK_INT >= 34)
                                HapticFeedbackConstants.SEGMENT_TICK else HapticFeedbackConstants.CLOCK_TICK)
                        }.onFailure { Log.w("BiliClean", "Gesture haptic unavailable", it) }
                        runCatching { seekFeedback.show(surface, player, delta) }
                            .onFailure { Log.w("BiliClean", "Gesture animation unavailable", it) }
                    }
                }
            }
        }.onFailure { Log.w("BiliClean", "Gesture seek failed", it) }
        return true // The middle region also consumes double-tap: never pause in this mode.
    }
    fun refresh(host: Activity, player: IMediaPlayer, playing: Boolean) {
        if (owner.get() !== host || media.get() !== player || !enabled() || ApplicationDelegate.getTopActivity() !== host) {
            controls?.visibility = View.GONE; return
        }
        val root = host.findViewById<ViewGroup>(android.R.id.content) ?: return
        val surface = surface(root, true) ?: run { controls?.visibility = View.GONE; return }
        var row = controls
        if (row == null || row.parent !== root) {
            clearControls()
            row = LinearLayout(host).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
                tag = "biliclean_center_controls"
                fun button(symbol: Int, label: String, action: () -> Unit) = ImageButton(host).apply {
                    setImageResource(symbol); setColorFilter(Color.WHITE)
                    contentDescription = label; tag = "biliclean_$label"
                    background = GradientDrawable().apply { setColor(0x99000000.toInt()); cornerRadius = 100f }
                    setOnClickListener { if (CleanRuntime.canAccess(host, player)) runCatching { action() }.onFailure { Log.w("BiliClean", label, it) } }
                }
                val size = (52 * host.resources.displayMetrics.density).toInt()
                fun add(control: View) { addView(control, LinearLayout.LayoutParams(size, size).apply { setMargins(size / 5, 0, size / 5, 0) }) }
                add(button(android.R.drawable.ic_media_previous, "上一集") { navigate(true) })
                add(button(android.R.drawable.ic_media_pause, "暂停或播放") { controller()?.let { invoke(it, if (media.get()?.isPlaying == true) "pause" else "resume") } })
                add(button(android.R.drawable.ic_media_next, "下一集") { navigate(false) })
            }
            root.addView(row, FrameLayout.LayoutParams(-2, -2)); controls = row
        }
        val bounds = screenBounds(surface) ?: return
        val origin = IntArray(2); root.getLocationOnScreen(origin)
        row.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        row.x = bounds.exactCenterX() - origin[0] - row.measuredWidth / 2f
        row.y = bounds.exactCenterY() - origin[1] - row.measuredHeight / 2f
        row.visibility = View.VISIBLE
        (row.getChildAt(1) as ImageButton).setImageResource(if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play)
        val nav = runCatching { director() }.getOrNull()
        for ((index, method) in listOf(0 to "hasPrevious", 2 to "hasNext")) {
            val available = nav != null && runCatching {
                (if (modernDirector(nav)) invoke(nav, method, false) else invoke(nav, method)) == true
            }.getOrDefault(false)
            row.getChildAt(index).isEnabled = available; row.getChildAt(index).alpha = if (available) 1f else .35f
        }
    }
    private fun clearControls() { (controls?.parent as? ViewGroup)?.removeView(controls); controls = null }
    fun clear() { clearControls(); seekFeedback.clear() }
    @JvmStatic fun cancelEndTimer() { armed = false; armedIdentity = null; armedCore.clear(); armedMedia.clear(); armedOwner.clear() }
    @JvmStatic fun isEndTimerArmed() = armed
    @JvmStatic fun armEndTimer(): Boolean {
        val host = activeOwner() ?: return false
        val player = media.get() ?: return false
        if (!CleanRuntime.canAccess(host, player) || runCatching { player.duration }.getOrDefault(0L) <= 0 || core.get() == null) return false
        armedCore = WeakReference(core.get()); armedMedia = WeakReference(player); armedOwner = WeakReference(host)
        armedIdentity = CleanMetadata.current(host); armed = true
        Toast.makeText(host, "将在当前视频播放结束后关闭播放页", Toast.LENGTH_LONG).show()
        return true
    }
    private val pressure = PlaybackPressure()
    @Volatile private var generation = 0L
    private var pressureTask: Runnable? = null

    fun cancelPressureCheck() {
        generation++
        pressureTask?.let { main.removeCallbacks(it) }
        pressureTask = null
    }

    @JvmStatic @Keep fun storyPreloadWindow(): Int = pressure.preloadWindow(SystemClock.elapsedRealtime())

    @Volatile private var nextActiveProbe = 0L
    private val probing = java.util.concurrent.atomic.AtomicBoolean()
    private var nextGraphicsSample = 0L

    // Reuse actual playback callbacks. No timer keeps the page, player or video alive.
    fun checkPlaying(host: Activity, player: IMediaPlayer) {
        val now = SystemClock.elapsedRealtime()
        if (probing.get() || now < nextActiveProbe || pressureTask != null) return
        if (host.javaClass.name != PORTRAIT &&
            host.javaClass.name != "com.bilibili.video.story.StoryVideoActivity") return
        nextActiveProbe = now + 1000
        if (!CleanRuntime.canAccess(host, player) || !host.hasWindowFocus() || host.isInMultiWindowMode ||
            (Build.VERSION.SDK_INT >= 26 && host.isInPictureInPictureMode) ||
            !runCatching { player.isPlaying }.getOrDefault(false)) return
        if (!probing.compareAndSet(false, true)) return
        val token = generation
        try {
            Thread({
                try {
                    android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
                    probePlaying(token)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                } catch (_: SecurityException) {
                    // Restricted procfs. Keep the existing player state.
                } finally {
                    nextActiveProbe = pressure.nextProbeAt(now, generation != token)
                    probing.set(false)
                }
            }, "StoryPressure").start()
        } catch (_: RuntimeException) {
            probing.set(false)
        }
    }

    private fun probePlaying(token: Long) {
        if (generation != token) return
        val directory = java.io.File("/proc/self/fd")
        val names = directory.list() ?: return
        val first = PlaybackPressure.lowCount(names)
        if (first < 0) return
        val second = if (first > PlaybackPressure.LIMIT) {
            Thread.sleep(500)
            if (generation != token) return
            PlaybackPressure.lowCount(directory.list())
        } else first
        if (second < 0 || generation != token) return
        val now = SystemClock.elapsedRealtime()
        val cleaned = pressure.playing(now, first, second, { generation == token }) {
            Runtime.getRuntime().gc()
        }
        if (generation != token) return
        // Diagnostics are aggregate counts only. Never persist paths or handles.
        var textures = -1
        if (now >= nextGraphicsSample && !cleaned) {
            nextGraphicsSample = now + 60000
            textures = 0
            for (name in names) {
                if (generation != token) return
                try {
                    if (android.system.Os.readlink("/proc/self/fd/$name").startsWith("/dmabuf:SurfaceTexture-")) textures++
                } catch (e: android.system.ErrnoException) {
                    if (e.errno != android.system.OsConstants.ENOENT) { textures = -1; break }
                }
            }
        }
        val after = if (cleaned) PlaybackPressure.lowCount(directory.list()) else -1
        Log.i("BiliClean", "story pressure count=${names.size} low=$first confirm=$second textures=$textures window=${pressure.preloadWindow(now)} gc=$cleaned after=$after")
    }

    private fun checkPaused() {
        if (!pressure.ready(SystemClock.elapsedRealtime())) return
        val host = activeOwner() ?: return
        when (host.javaClass.name) {
            PORTRAIT, "com.bilibili.video.story.StoryVideoActivity",
            "com.bilibili.ship.theseus.detail.UnitedBizDetailsActivity" -> Unit
            else -> return
        }
        val token = generation
        val page = owner
        val session = media
        val source = core
        val task = Runnable {
            pressureTask = null
            val activity = page.get() ?: return@Runnable
            val player = session.get() ?: return@Runnable
            val current = source.get() ?: return@Runnable
            if (token != generation || core.get() !== current || activeOwner() !== activity ||
                !CleanRuntime.canAccess(activity, player) || !activity.hasWindowFocus() ||
                activity.isInMultiWindowMode || (Build.VERSION.SDK_INT >= 26 && activity.isInPictureInPictureMode))
                return@Runnable
            if (!runCatching { invoke(current, "getState") == 5 }.getOrDefault(false)) return@Runnable
            Thread({
                if (pressure.check(SystemClock.elapsedRealtime()) { generation == token })
                    Log.i("BiliClean", "paused playback: requested cleanup under FD pressure")
            }, "PlaybackCleanup").start()
        }
        pressureTask = task
        main.postDelayed(task, 1500)
    }

    @JvmStatic fun stateChanged(source: Any, state: Int): Boolean {
        fun notifyState() {
            if (core.get() !== source) return
            cancelPressureCheck()
            media.get()?.let { CleanRuntime.signal(it, true) }
            if (state == 5 || state == 101) checkPaused()
        }
        if (Looper.myLooper() == Looper.getMainLooper()) notifyState() else main.post { notifyState() }
        if (state != 6 || !armed || source !== armedCore.get()) return false
        val host = armedOwner.get() ?: return false
        val currentIdentity = CleanMetadata.current(host)
        if (armedIdentity != null && currentIdentity != null && currentIdentity != armedIdentity) { cancelEndTimer(); return false }
        val player = armedMedia.get(); cancelEndTimer()
        // Consume completion before native next-video observers run. Closing the whole
        // Bilibili task also prevents an older details Activity from resuming playback.
        main.post {
            if (player == null || media.get() !== player || core.get() !== source ||
                owner.get() !== host || host.isDestroyed || host.isFinishing) return@post
            runCatching { host.finishAffinity() }
                .onFailure { Log.w("BiliClean", "Timer task close failed", it); host.finish() }
        }
        Log.i("BiliClean", "end-of-video timer completed; autoplay suppressed")
        return true
    }
    @JvmStatic fun timerItems(original: Any): Any = runCatching {
        val type = original.javaClass.componentType!!
        val length = java.lang.reflect.Array.getLength(original)
        val result = java.lang.reflect.Array.newInstance(type, length + 1)
        System.arraycopy(original, 0, result, 0, length)
        val item = type.getConstructor(java.lang.Long::class.java, String::class.java, Int::class.javaPrimitiveType)
            .newInstance(null, "播放到当前视频结束", 6)
        java.lang.reflect.Array.set(result, length, item); result
    }.getOrElse { Log.w("BiliClean", "Timer menu failed", it); original }
    @JvmStatic fun globalTimerItems(adapter: Any, original: List<*>): List<*> = runCatching {
        if (original.isEmpty()) return original // Native onStop clears its adapter.
        val dialog = field(adapter, "c") ?: return original
        if (field(dialog, "a") !== activeOwner()) return original
        val type = original.first()!!.javaClass
        val ctor = type.constructors.single()
        val rows = original.map { item ->
            item!!
            ctor.newInstance(field(item, "a"), if (field(item, "b") == 2) 0 else field(item, "b"),
                !armed && field(item, "c") == true, field(item, "d"))
        }.toMutableList()
        rows.add(ctor.newInstance(-2L, 2, armed, MutableStateFlow("播放到当前视频结束")))
        rows
    }.getOrElse { Log.w("BiliClean", "Global timer menu failed", it); original }
    @JvmStatic fun globalTimerClick(listener: Any, item: Any): Boolean = runCatching {
        if (item.javaClass.name != "com.bilibili.app.comm.timing.ui.TimingReminderSelectDialog\$b") return false
        if (field(item, "a") != -2L) { cancelEndTimer(); return false }
        val dialog = field(listener, "b") as Dialog
        field(dialog, "k")?.let { invoke(it, "l", 0L, false) }
        if (armEndTimer()) dialog.dismiss()
        else Toast.makeText(dialog.context, "播放器尚未准备好，请稍后重试", Toast.LENGTH_SHORT).show()
        true
    }.getOrElse { Log.w("BiliClean", "Global timer selection failed", it); false }
    @JvmStatic fun timerClick(listener: Any): Boolean = runCatching {
        val item = field(listener, "c") ?: return false
        if (field(item, "a") != 6) { cancelEndTimer(); return false }
        val adapter = field(listener, "b")!!
        val callback = field(adapter, "b")!!
        val dialog = field(callback, "d") as Dialog
        val client = field(dialog, "f")!!
        invoke(client, "getService")?.let { invoke(it, "startShutOffTiming", 0L, false) }
        if (armEndTimer()) dialog.dismiss()
        else Toast.makeText(dialog.context, "播放器尚未准备好，请稍后重试", Toast.LENGTH_SHORT).show()
        true
    }.getOrElse { Log.w("BiliClean", "Timer selection failed", it); false }
    @JvmStatic fun timerOpened(dialog: Any) {
        if (armed) runCatching {
            val adapter = field(dialog, "b") ?: return
            adapter.javaClass.getDeclaredField("c").apply { isAccessible = true }.setInt(adapter, 6)
            invoke(adapter, "notifyDataSetChanged")
        }.onFailure { Log.w("BiliClean", "Timer selection display failed", it) }
    }
    @JvmStatic fun timerPanel(widget: Any, original: View): View {
        val layout = LinearLayout(original.context).apply { orientation = LinearLayout.VERTICAL }
        layout.addView(original, LinearLayout.LayoutParams(-1, 0, 1f))
        layout.addView(TextView(original.context).apply {
            text = "播放到当前视频结束"; textSize = 16f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            minHeight = (52 * resources.displayMetrics.density).toInt()
            setOnClickListener { runCatching {
                field(widget, "b")?.let { invoke(it, "getService") }?.let { invoke(it, "startShutOffTiming", 0L, false) }
                if (armEndTimer()) {
                    val c = field(widget, "a")!!
                    invoke(c, "getFunctionWidgetService")?.let { invoke(it, "hideWidget", invoke(widget, "getToken")) }
                }
            }.onFailure { Log.w("BiliClean", "Fullscreen timer failed", it) } }
        }, LinearLayout.LayoutParams(-1, -2))
        return layout
    }
}
