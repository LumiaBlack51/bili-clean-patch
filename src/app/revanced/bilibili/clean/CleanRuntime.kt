package app.revanced.bilibili.clean

import android.app.Activity
import android.app.AlertDialog
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.SystemClock
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.Keep
import app.revanced.bilibili.patches.main.ApplicationDelegate
import app.revanced.bilibili.settings.Settings
import app.revanced.bilibili.utils.av2bv
import org.json.JSONArray
import tv.danmaku.ijk.media.player.IMediaPlayer
import java.lang.ref.WeakReference
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/** No cookies, account ID, membership lookup, write API, or telemetry. */
object CleanRuntime {
    private val main = Handler(Looper.getMainLooper())
    private val network = Executors.newSingleThreadExecutor()
    private val engine = SkipEngine()
    // Local intervals share the native timeline, but never become community records.
    private val replay = ReplayGate()
    private val localEngine = SkipEngine()
    private var player = WeakReference<IMediaPlayer>(null)
    private var activity = WeakReference<Activity>(null)
    private var marker: TextView? = null
    // Requests depend on settings. Replay and ONCE history belong to the video part.
    private data class Selection(val id: Pair<String, Long>, val source: String, val local: Boolean) {
        val video = "${id.first}:${id.second}"
    }
    private var selection: Selection? = null
    @Volatile private var epoch = 0L
    private var fallback: (() -> Unit)? = null
    private var localRunning = false
    private var awaitingCommunity = false
    private var recheck = false
    @Volatile private var localEpoch = 0L
    private val analysis = LocalAnalysisGate()

    private fun stopLocal() {
        localEpoch++
        localRunning = false
        analysis.reset()
        fallback = null
    }

    private fun interruptLocal() {
        if (awaitingCommunity || fallback != null || localRunning || localEngine.markers().isNotEmpty()) {
            // A new community mark on resume takes priority over cached predictions.
            epoch++
            awaitingCommunity = false
            recheck = true
            localEngine.clearMarkers()
            Log.i("BiliClean", "SSN interrupted; confirm community before resume")
        }
        stopLocal()
    }

    private fun resetSelection() {
        stopLocal()
        awaitingCommunity = false
        recheck = false
        replay.unbind(SystemClock.uptimeMillis())
        localEngine.reset()
        engine.reset()
        selection = null
        clearMarkers()
        epoch++
    }

    private fun clearMarkers() {
        marker?.visibility = android.view.View.GONE
        hideManual()
        ui.clear()
    }

    private fun hideManual() {
        manual?.visibility = android.view.View.GONE
        manual?.setOnClickListener(null)
    }

    private var status = "等待视频信息"
    private var failedSeek = false
    private val ui = AirborneUi()
    private var manual: TextView? = null
    private var pendingSeekUntil = 0L

    // All binding, lifecycle and audio callbacks run on the main looper.
    private var foreground = WeakReference<Activity>(null)
    private var audio: AudioManager? = null
    private val gate = PlaybackGate()
    private var cachedDuration = 0L
    private var cachedPosition = -1L
    private var idleSince = 0L
    private val pauseTimeout = Runnable {
        if (gate.idle() && (fallback != null || localRunning)) interruptLocal()
    }

    fun boundTo(host: Activity, value: IMediaPlayer) =
        player.get() === value && activity.get() === host

    // Called on the UI thread by the active player only. Never post a second timer chain.
    fun signal(value: IMediaPlayer, stateChange: Boolean = false) {
        if (player.get() === value && foreground.get() === activity.get() &&
            gate.wake(SystemClock.uptimeMillis(), stateChange)) schedule(if (stateChange) 100 else 0)
    }

    private fun rest() {
        val now = SystemClock.uptimeMillis()
        gate.sleep(now)
        val nowElapsed = SystemClock.elapsedRealtime()
        analysis.update(nowElapsed, false)
        if (idleSince != 0L && now - idleSince >= 10000L && (fallback != null || localRunning))
            interruptLocal()
        if (idleSince == 0L) {
            idleSince = now
            main.postDelayed(pauseTimeout, 10000)
            Log.i("BiliClean", "playback idle; timed media reads suspended")
        }
    }

    private fun leaveRest() {
        if (idleSince != 0L) {
            Log.i("BiliClean", "playback idle ended ms=${SystemClock.uptimeMillis() - idleSince}")
            idleSince = 0L
            main.removeCallbacks(pauseTimeout)
        }
    }
    private val outputs = object : AudioDeviceCallback() {
        override fun onAudioDevicesRemoved(devices: Array<out AudioDeviceInfo>) {
            if (devices.any { it.isSink }) outputRemoved()
        }
    }

    private fun outputRemoved() {
        gate.outputRemoved(SystemClock.uptimeMillis())
        suspendPolling()
        schedule(1000)
        Log.i("BiliClean", "audio output removed, polling suspended")
    }

    private fun schedule(delay: Long) {
        main.removeCallbacks(tick)
        val host = activity.get() ?: return
        if (host !== foreground.get() || host.isFinishing || host.isDestroyed) return
        main.postDelayed(tick, delay)
    }

    @Keep @JvmStatic fun paused(host: Activity) {
        CleanStoryLandscape.paused(host)
        if (foreground.get() === host) foreground.clear()
        if (activity.get() === host) suspendPolling()
    }

    @Keep @JvmStatic fun destroyed(host: Activity) {
        if (activity.get() === host) detach()
    }

    fun inForeground(host: Activity) = foreground.get() === host

    fun resumed(host: Activity) {
        foreground = WeakReference(host)
        if (activity.get() === host) {
            gate.resume()
            schedule(350)
        }
    }

    fun canAccess(host: Activity, media: IMediaPlayer?): Boolean =
        media != null && player.get() === media && activity.get() === host &&
        foreground.get() === host && !host.isDestroyed && !host.isFinishing &&
        ApplicationDelegate.getTopActivity() === host && CleanPlayback.owns(host, media) &&
        gate.ready(SystemClock.uptimeMillis())

    @Keep @JvmStatic
    fun onPrepared(value: IMediaPlayer) {
        main.post {
            val host = ApplicationDelegate.getTopActivity() ?: return@post
            if (host.isDestroyed || host.isFinishing || !inForeground(host) ||
                !CleanPlayback.owns(host, value)) return@post
            if (boundTo(host, value)) {
                signal(value, true)
                return@post
            }
            val incoming = CleanMetadata.current(host)
            val transfer = player.get() === value && incoming != null &&
                selection?.id == (av2bv(incoming.first) to incoming.second)
            detach(transfer)
            player = WeakReference(value)
            activity = WeakReference(host)
            runCatching {
                val manager = host.applicationContext.getSystemService(AudioManager::class.java) ?: return@runCatching
                manager.registerAudioDeviceCallback(outputs, main)
                audio = manager
            }.onFailure { Log.w("BiliClean", "Audio route callback unavailable") }
            schedule(500)
        }
    }

    private fun suspendPolling() {
        CleanPlayback.cancelPressureCheck()
        interruptLocal()
        main.removeCallbacks(tick)
        leaveRest()
        gate.resume()
        CleanPlayback.clear()
        // Hidden buttons still retain their Activity and the last player via onClick.
        // The next foreground tick creates new buttons for the current owner.
        marker?.setOnClickListener(null)
        (marker?.parent as? ViewGroup)?.removeView(marker)
        marker = null
        manual?.setOnClickListener(null)
        (manual?.parent as? ViewGroup)?.removeView(manual)
        manual = null
        ui.clear()
    }

    private fun detach(keepSelection: Boolean = false) {
        suspendPolling()
        runCatching { audio?.unregisterAudioDeviceCallback(outputs) }
        audio = null
        player.clear()
        activity.clear()
        pendingSeekUntil = 0L
        if (!keepSelection) {
            cachedDuration = 0L
            cachedPosition = -1L
            resetSelection()
        }
        failedSeek = false
    }

    fun viewerSeek(media: IMediaPlayer, target: Long) {
        val host = activity.get() ?: return
        if (target < 0 || !canAccess(host, media) || !Settings.CleanAirborne()) return
        // The first seek may precede the first poll, or arrive while paused without
        // a known duration. Bind the confirmed part before recording the destination.
        val current = currentSelection(host) ?: run { replay.reset(); return }
        select(current)
        cachedPosition = target
        replay.userSeek(target, SystemClock.uptimeMillis())
        signal(media, true)
        gate.interrupted()
        Log.i("BiliClean", "timeline seek target=$target")
    }

    private fun identity(): Pair<String, Long>? {
        val owner = activity.get() ?: return null
        val (aid, cid) = CleanMetadata.current(owner) ?: return null
        return av2bv(aid) to cid
    }

    private fun currentSelection(host: Activity): Selection? {
        val id = identity() ?: return null
        return Selection(id, AirborneConfig.source(host), Settings.CleanLocalSponsor() &&
            LocalAnalysisGate.automatic(AirborneConfig.mode(host, "sponsor")))
    }

    private fun isCurrent(host: Activity, selected: Selection): Boolean =
        activity.get() === host && selection == selected && Settings.CleanAirborne() &&
            currentSelection(host) == selected

    private fun select(next: Selection) {
        if (selection == next) return
        // Invalidate listeners and work before any early return for a paused player.
        epoch++
        stopLocal()
        awaitingCommunity = false
        recheck = true
        gate.interrupted()
        if (selection?.id != next.id) {
            cachedDuration = 0L
            cachedPosition = -1L
            pendingSeekUntil = 0L
            replay.bind(next.id.first, next.id.second, SystemClock.uptimeMillis())
        }
        analysis.newVideo()
        selection = next
        engine.select(next.video)
        localEngine.select(next.video)
        engine.clearMarkers()
        localEngine.clearMarkers()
        clearMarkers()
    }

    // An in-player dialog can change settings while the idle timer is asleep.
    fun configurationChanged() {
        val host = activity.get() ?: return
        if (!inForeground(host)) return
        if (Settings.CleanAirborne()) currentSelection(host)?.let { select(it) }
        schedule(0)
    }

    private val tick: Runnable = object : Runnable {
        override fun run() {
            val host = activity.get()
            val media = player.get()
            if (host == null || host.isDestroyed || host.isFinishing || media == null) { detach(); return }
            if (!canAccess(host, media)) {
                if (!CleanPlayback.owns(host, media)) { detach(); return }
                schedule(350)
                return
            }
            try {
                val airborne = Settings.CleanAirborne()
                val gestures = CleanPlayback.enabled()
                if (!airborne && !gestures) {
                    if (selection != null) resetSelection()
                    CleanPlayback.clear()
                    return
                }
                val playing = media.isPlaying
                if (playing) {
                    leaveRest()
                    CleanPlayback.checkPlaying(host, media)
                } else rest()
                CleanPlayback.refresh(host, media, playing)
                if (!airborne) {
                    replay.reset()
                    if (selection != null) resetSelection()
                    if (playing) schedule(500)
                    return
                }
                val selected = currentSelection(host)
                if (selected == null) {
                    if (selection != null) resetSelection()
                    if (playing) schedule(250)
                    return
                }
                select(selected)
                val duration = if (cachedDuration > 0L) cachedDuration else {
                    if (!playing) return
                    media.duration.also { cachedDuration = it }
                }
                if (duration <= 0) { schedule(500); return }
                if (recheck && playing) {
                    stopLocal()
                    recheck = false
                    gate.interrupted()
                    failedSeek = false
                    val generation = engine.select(selected.video)
                    val requestEpoch = ++epoch
                    ui.clear()
                    status = "读取片段标记…"
                    awaitingCommunity = true
                    fetch(selected, generation, requestEpoch, duration)
                }
                val position = if (playing) media.currentPosition.also { cachedPosition = it } else cachedPosition
                val uptime = SystemClock.uptimeMillis()
                val holding = replay.hold(ui.isScrubbing(), position, uptime)
                val advancing = gate.advancing(playing && !holding, position)
                if (fallback != null || localRunning) {
                    val now = SystemClock.elapsedRealtime()
                    analysis.update(now, advancing)
                    if (analysis.release(now)) interruptLocal()
                    if (!localRunning && analysis.stable(now)) fallback?.invoke()
                }
                val local = selected.local && engine.markers().isEmpty() && localEngine.markers().isNotEmpty()
                val active = if (local) localEngine else engine
                if (advancing) replay.advanced(position, uptime, active.markers())
                val canSeek = !failedSeek && uptime >= pendingSeekUntil
                val segment = active.at(position, advancing, canSeek) {
                    if (replay.protects(it)) SkipEngine.Mode.SHOW else AirborneConfig.mode(host, it.category)
                }
                if (segment != null) seek(host, media, segment, automatic = true, background = local)
                showManual(host, media, position)
                // A host title/progress-view failure must not prevent the actionable button.
                val controlsVisible = runCatching { ui.update(host, active.markers(), duration, local) }
                    .onFailure { Log.w("BiliClean", "marker-ui type=${it.javaClass.simpleName}") }
                    .getOrDefault(false)
                if (controlsVisible && !local) showMarker(host) else marker?.visibility = android.view.View.GONE
                if (!playing) return
            } catch (e: Exception) {
                // A released player must not be retried on a one-second error loop.
                rest()
                status = "播放器暂不可用"
                Log.w("BiliClean", "player-state type=${e.javaClass.simpleName}")
                return
            }
            schedule(200)
        }
    }

    private fun fetch(selected: Selection, generation: Long, requestEpoch: Long, duration: Long) {
        val (bvid, cid) = selected.id
        val source = selected.source
        val localEnabled = selected.local
        network.execute {
            val reply = try {
                AirborneSources.query(source, { requestEpoch == epoch }) { host ->
                    readSegments(host, bvid, cid, duration)
                } ?: return@execute
            } catch (e: Exception) {
                Log.w("BiliClean", "fetch-failed type=${e.javaClass.simpleName}")
                null
            }
            val confirmed = if (LocalAnalysisGate.eligible(localEnabled, reply)) {
                try {
                    LocalAnalysisGate.confirmedEmpty(source, reply, { requestEpoch == epoch }) { host ->
                        readSegments(host, bvid, cid, duration)
                    }
                } catch (e: Exception) {
                    Log.w("BiliClean", "SSN community check failed type=${e.javaClass.simpleName}")
                    false
                }
            } else false
            main.post {
                val host = activity.get() ?: return@post
                if (requestEpoch != epoch || !isCurrent(host, selected)) return@post
                val result = reply?.segments.orEmpty()
                if (engine.load(generation, result, duration)) {
                    awaitingCommunity = false
                    status = when {
                        reply == null -> "标记读取失败，正常播放不受影响"
                        result.isEmpty() -> "此视频暂无匹配的片段标记"
                        else -> "${result.size} 个片段标记 · ${reply.host}"
                    }
                    Log.i("BiliClean", "markers video=$bvid:$cid count=${result.size} status=$status")
                    Log.i("BiliClean", "SSN community-empty=$confirmed enabled=$localEnabled marked=${result.size}")
                    if (gate.idle()) {
                        // A community reply may arrive after pausing. Render from the
                        // current selection without reading the paused player.
                        val paused = player.get()
                        if (paused != null && canAccess(host, paused)) {
                            showManual(host, paused, cachedPosition)
                            runCatching { if (ui.update(host, result, duration)) showMarker(host) }
                        }
                    }
                    if (confirmed) {
                        fallback = start@{
                            val owner = activity.get() ?: return@start
                            val media = CleanMetadata.media(owner) ?: return@start
                            if (requestEpoch != epoch || !isCurrent(owner, selected) ||
                                media.cid != cid || av2bv(media.aid) != bvid) return@start
                            if (media.audio.isEmpty() || duration !in 6000L..7_200_000L ||
                                !LocalAnalysisGate.automatic(AirborneConfig.mode(owner, "sponsor")) ||
                                !analysis.beginAttempt()) {
                                Log.i("BiliClean", "SSN skipped: audio, duration, policy or attempt limit")
                                fallback = null
                                return@start
                            }
                            localRunning = true
                            val ticket = ++localEpoch
                            val localGeneration = localEngine.select(selected.video)
                            Log.i("BiliClean", "SSN queued after stable playback")
                            val current = { requestEpoch == epoch && ticket == localEpoch }
                            LocalSponsor.submit(owner.applicationContext, bvid, cid, duration, media.audio,
                                current, { current() && analysis.active(SystemClock.elapsedRealtime()) }) { found ->
                                if (!current()) return@submit
                                stopLocal()
                                val activeHost = activity.get() ?: return@submit
                                if (!isCurrent(activeHost, selected)) return@submit
                                if (found != null && engine.markers().isEmpty()) {
                                    // Only cancelled attempts consume the bounded restart budget.
                                    analysis.newVideo()
                                    localEngine.load(localGeneration, found, duration)
                                }
                                Log.i("BiliClean", "Local sponsor result count=${found?.size}")
                            }
                        }
                    }
                }
            }
        }
    }

    private fun readSegments(host: String, bvid: String, cid: Long, duration: Long): List<SkipEngine.Segment> {
        val categories = java.net.URLEncoder.encode(JSONArray(AirborneConfig.categories.map { it.key }).toString(), "UTF-8")
        val connection = URL("https://$host/api/skipSegments?videoID=$bvid&cid=$cid&categories=$categories")
            .openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 3500
            connection.readTimeout = 4500
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("User-Agent", "BiliCleanPatch/${CleanUpdate.VERSION}")
            connection.setRequestProperty("origin", "BiliCleanPatch")
            connection.setRequestProperty("x-ext-version", CleanUpdate.VERSION)
            val code = connection.responseCode
            if (code == 404 && connection.contentType?.contains("text/html", ignoreCase = true) == false)
                return emptyList()
            check(code == 200) { "HTTP $code" }
            val bytes = connection.inputStream.use { stream ->
                val buffer = java.io.ByteArrayOutputStream()
                val chunk = ByteArray(8192)
                while (true) {
                    val n = stream.read(chunk)
                    if (n < 0) break
                    require(buffer.size() + n <= 1024 * 1024) { "response too large" }
                    buffer.write(chunk, 0, n)
                }
                buffer.toByteArray()
            }
            val data = JSONArray(String(bytes, Charsets.UTF_8))
            val result = (0 until data.length()).mapNotNull { i ->
                val item = data.optJSONObject(i) ?: return@mapNotNull null
                val range = item.optJSONArray("segment") ?: return@mapNotNull null
                if (item.optString("cid") != cid.toString() ||
                    AirborneConfig.category(item.optString("category")) == null ||
                    item.optString("actionType") !in setOf("skip", "full", "poi", "mute") || range.length() != 2)
                    return@mapNotNull null
                val start = range.optDouble(0)
                val end = range.optDouble(1)
                val videoDuration = item.optDouble("videoDuration")
                val action = item.optString("actionType")
                if (!start.isFinite() || !end.isFinite() || start < 0 || end < start ||
                    (end == start && action !in setOf("full", "poi")) ||
                    end * 1000 > duration + 1000 || start * 1000 > duration ||
                    !videoDuration.isFinite() || videoDuration < 0 ||
                    (videoDuration != 0.0 && kotlin.math.abs(videoDuration * 1000 - duration) > 3000)) return@mapNotNull null
                val uuid = item.opt("UUID") as? String ?: return@mapNotNull null
                val startMs = (start * 1000).toLong()
                val endMs = minOf((end * 1000).toLong(), duration)
                if (uuid.isBlank() || (startMs >= endMs && action != "full" && action != "poi")) null
                else SkipEngine.Segment(uuid, startMs, endMs, item.optString("category"), action)
            }
            check(data.length() == 0 || result.isNotEmpty()) { "Unverified community reply" }
            return result.distinctBy { it.id }
        } finally {
            connection.disconnect()
        }
    }

    private fun showMarker(host: Activity) {
        val root = host.findViewById<ViewGroup>(android.R.id.content) ?: return
        if (marker?.parent !== root) {
            (marker?.parent as? ViewGroup)?.removeView(marker)
            marker = null
        }
        if (marker == null) {
            val text = TextView(host)
            text.textSize = 12f
            text.setTextColor(0xffffffff.toInt())
            text.setBackgroundColor(0xcc303030.toInt())
            text.setPadding(16, 8, 16, 8)
            val layout = FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END)
            layout.topMargin = (56 * host.resources.displayMetrics.density).toInt()
            root.addView(text, layout)
            text.setOnClickListener { showDetails(host) }
            marker = text
        }
        marker?.visibility = android.view.View.VISIBLE
        marker?.let { if (root.getChildAt(root.childCount - 1) !== it) it.bringToFront() }
        val visible = engine.markers().filter { AirborneConfig.mode(host, it.category) != SkipEngine.Mode.DISABLED }
        val label = if (visible.isEmpty()) {
            if (engine.markers().isEmpty()) "空降助手 · $status" else "空降助手 · 分类已禁用 ›"
        } else "空降助手 · ${visible.size}处标记 ›"
        if (marker?.text?.toString() != label) marker?.text = label
    }

    private fun time(ms: Long): String = "%02d:%02d".format(ms / 60000, ms / 1000 % 60)

    private fun seek(host: Activity, media: IMediaPlayer, segment: SkipEngine.Segment, automatic: Boolean,
                     background: Boolean = false) {
        try {
            val selected = selection ?: return
            if (!canAccess(host, media) || !isCurrent(host, selected) || (automatic && !media.isPlaying)) return
            val from = media.currentPosition
            if (automatic && from !in segment.start until segment.end) return
            val target = if (segment.action == "poi") segment.start else segment.end
            media.seekTo(target)
            CleanPlayback.clearGestureSeek()
            if (background) localEngine.acknowledge(segment) else engine.acknowledge(segment)
            pendingSeekUntil = android.os.SystemClock.uptimeMillis() + 1500
            Log.i("BiliClean", "seek-request video=${selected.video} from=$from to=$target category=${segment.category} automatic=$automatic uuid=${segment.id}")
            if (!background && Settings.CleanNotice()) Toast.makeText(host,
                "空降助手：${if (segment.action == "poi") "跳至" else "跳过"}${AirborneConfig.title(segment.category)} ${time(target)}", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            failedSeek = true
            if (!background) status = "跳转失败，自动跳过已暂停"
            Log.w("BiliClean", "seek-failed type=${e.javaClass.simpleName}")
        }
    }

    private fun showManual(host: Activity, media: IMediaPlayer, position: Long) {
        val current = engine.manualAt(position) { AirborneConfig.mode(host, it.category) }
        if (current == null) { hideManual(); return }
        val root = host.findViewById<ViewGroup>(android.R.id.content) ?: return
        if (manual?.parent !== root) {
            (manual?.parent as? ViewGroup)?.removeView(manual)
            manual = null
        }
        if (manual == null) {
            manual = TextView(host).apply {
                textSize = 15f; setTextColor(0xffffffff.toInt()); setBackgroundColor(0xee303030.toInt())
                setPadding(24, 16, 24, 16)
                elevation = 24 * host.resources.displayMetrics.density
                root.addView(this, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply {
                    topMargin = (96 * host.resources.displayMetrics.density).toInt()
                })
            }
        }
        val selectedEpoch = epoch
        manual?.apply {
            visibility = android.view.View.VISIBLE
            bringToFront()
            text = "跳过${AirborneConfig.title(current.category)} → ${time(current.end)}"
            setOnClickListener {
                if (epoch == selectedEpoch && canAccess(host, media) && Settings.CleanAirborne() &&
                    AirborneConfig.mode(host, current.category) == SkipEngine.Mode.MANUAL &&
                    runCatching { media.currentPosition in current.start until current.end }.getOrDefault(false)) seek(host, media, current, false)
            }
        }
    }

    private fun showDetails(host: Activity) {
        val selected = selection ?: return
        if (!isCurrent(host, selected)) return
        val selectedEpoch = epoch
        val marks = engine.markers().filter { AirborneConfig.mode(host, it.category) != SkipEngine.Mode.DISABLED }
        val labels = marks.map {
            val range = if (it.action == "full") "全片标签" else "${time(it.start)}–${time(it.end)}"
            val mode = if (it.action == "full") "全片标签（仅显示）" else if (it.action == "mute")
                if (AirborneConfig.mode(host, it.category) == SkipEngine.Mode.MANUAL) "静音标记 · 手动跳过" else "静音标记（仅显示）"
            else if (it.action == "poi") "点击跳至精彩时刻" else
                AirborneConfig.labels[AirborneConfig.mode(host, it.category).ordinal]
            "● ${AirborneConfig.title(it.category)}  $range\n$mode"
        }.toTypedArray()
        val dialog = AlertDialog.Builder(host).setTitle(if (marks.isEmpty()) "空降助手 · 片段详情" else "空降助手 · $status")
            .setNegativeButton("关闭", null)
            .setNeutralButton("空降源与分类") { _, _ -> AirborneConfigDialog.show(host) }
        if (marks.isEmpty()) dialog.setMessage(status)
        else dialog.setItems(labels) { _, index ->
            val s = marks[index]
            if (s.action == "full") return@setItems
            AlertDialog.Builder(host).setTitle(AirborneConfig.title(s.category))
                .setMessage("${time(s.start)}–${time(s.end)}")
                .setPositiveButton(if (s.action == "poi") "跳至此处" else "跳过此片段") { _, _ ->
                    if (epoch == selectedEpoch && isCurrent(host, selected)) player.get()?.let { seek(host, it, s, false) }
                }.setNegativeButton("取消", null).show()
        }
        dialog.show()
    }
}
