@file:Suppress("UNUSED_PARAMETER")

package app.revanced.bilibili.clean

import android.app.Activity
import android.app.Dialog
import android.os.Handler
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import app.revanced.bilibili.patches.main.ApplicationDelegate.host
import com.bilibili.app.comm.timing.ui.TimingReminderSelectDialog
import tv.danmaku.ijk.media.player.IMediaPlayer
import java.io.File

object CleanMetadata {
    var slot = Any()
    var id: Pair<Long, Long>? = null
    fun current(host: Activity) = id
    fun session(host: Activity) = slot
    fun transfer(a: Activity, b: Activity) = false
}

object CleanStoryLandscape { fun resumed(host: Activity) {} }

object CleanRuntime {
    var available = true
    fun resumed(host: Activity) {}
    fun inForeground(host: Activity) = true
    fun onPrepared(player: IMediaPlayer) {}
    fun signal(player: IMediaPlayer, changed: Boolean = false) {}
    fun viewerSeek(player: IMediaPlayer, target: Long) {}
    fun boundTo(host: Activity, player: IMediaPlayer) = true
    fun canAccess(host: Activity, player: IMediaPlayer?) =
        available && player != null && CleanPlayback.owns(host, player)
}

private class Box {
    var bound: View? = null
    fun getRenderContainerService() = this
    fun getPanelContainer() = this
    fun getView() = bound
}
private class Core(val a: Box = Box())
private class Callback(val a: Core)
private class Service {
    var remaining = 1_800_000L
    fun getService() = this
    fun l(time: Long, flag: Boolean) = startShutOffTiming(time, flag)
    fun startShutOffTiming(time: Long, flag: Boolean) {
        CleanPlayback.cancelEndTimer()
        remaining = time
    }
}
private class Menu(val k: Service, val f: Service = k) : Dialog(host)
private class Listener(val b: Any, val c: Any? = null)
private class CallbackMenu(val d: Menu)
private class Option(val a: Int = 6)
private class Widget(val b: Service) {
    val a = this
    fun getFunctionWidgetService() = this
    fun getToken() = this
    fun hideWidget(t: Any) {}
}

private val core = Core()
private val player = IMediaPlayer()
private fun prepare(c: Core = core, p: IMediaPlayer = player) = CleanPlayback.prepared(Callback(c), p)

private fun timers() = with(CleanPlayback) {
    for (entry in 0..2) for (mode in 0..2) {
        cancelEndTimer()
        player.duration = if (mode == 0) 0 else 90_000
        CleanRuntime.available = mode != 1
        val service = Service()
        val dialog = Menu(service)
        Toast.last = ""
        when (entry) {
            0 -> check(globalTimerClick(Listener(dialog), TimingReminderSelectDialog.b(-2)))
            1 -> check(timerClick(Listener(Listener(CallbackMenu(dialog)), Option())))
            2 -> (timerPanel(Widget(service), View(host)) as ViewGroup).getChildAt(1).click!!()
        }
        check(isEndTimerArmed() == (mode == 2))
        if (entry != 2) check(dialog.dismissed == (mode == 2))
        if (mode != 2) {
            check(service.remaining == 1_800_000L)
            check(Toast.last.contains("尚未准备好"))
        } else check(service.remaining == 0L)
    }

    val one = 1L to 1L
    val two = 1L to 2L
    check(armEndTimer())
    CleanMetadata.id = one
    prepare()
    check(isEndTimerArmed())
    CleanMetadata.id = two
    prepare()
    check(!isEndTimerArmed() && !stateChanged(core, 6))

    for (rebinding in listOf(false, true)) {
        CleanMetadata.id = one
        check(armEndTimer() && stateChanged(core, 6) && !isEndTimerArmed())
        CleanMetadata.id = two
        if (rebinding) prepare()
        Handler.queue.removeFirst().run()
        check(host.finishes == 0)
    }
    CleanMetadata.id = null
    check(armEndTimer())
    CleanMetadata.slot = Any()
    prepare()
    check(!isEndTimerArmed())

    CleanMetadata.id = one
    check(armEndTimer())
    val newCore = Core()
    val nextPlayer = IMediaPlayer()
    prepare(newCore, nextPlayer)
    check(isEndTimerArmed() && stateChanged(newCore, 6))
    Handler.queue.removeFirst().run()
    check(host.finishes == 1)
    prepare()
}

private fun gestures() = with(CleanPlayback) {
    player.duration = 300_000L
    val root = host.decorView
    val old = ViewGroup(host).apply { id = 1; width = 800; clip = 450 }
    val current = ViewGroup(host).apply { id = 1; left = 500; width = 500; addView(View(host).apply { id = 2 }) }
    fun tap(x: Int): Boolean {
        SystemClock.now += 300
        return doubleTap(MotionEvent(80f + x, 50f + 250))
    }
    root.addView(old)
    check(!tap(550) && player.seeks.isEmpty())
    root.addView(current)
    check(tap(550) && player.seeks.last() == 110_000L && old.ticks == 0 && current.ticks == 1)
    refresh(host, player, true)
    check(root.children.last().x == 750f)
    clear()
    root.children.reverse()
    old.clip = 800
    old.addView(View(host).apply { id = 2 })
    core.a.bound = current
    check(!tap(300) && tap(550) && old.ticks == 0)
    refresh(host, player, true)
    check(root.children.last().x == 750f)
    fun reset() { clear(); player.currentPosition = 120_000; player.seeks.clear() }
    fun seconds() = field(field(CleanPlayback, "seekFeedback")!!, "seconds")
    for (delayed in listOf(false, true)) {
        player.delayed = delayed
        reset()
        check(tap(950) && tap(950) && player.seeks == listOf(130_000L, 140_000L) && seconds() == 20)
        reset()
        check(tap(550) && tap(550) && player.seeks == listOf(110_000L, 100_000L) && seconds() == 20)
        reset()
        check(tap(950) && tap(550) && player.seeks == listOf(130_000L, 120_000L) && seconds() == 10)
        if (delayed) player.currentPosition = 130_000L // first acknowledgement arrives late
        check(tap(550) && player.seeks.last() == 110_000L && seconds() == 20)
    }
    for (reason in 0..4) {
        reset()
        check(tap(950))
        when (reason) {
            0 -> hostSeek(core, 120_000)
            1 -> SystemClock.now += 1201
            2 -> CleanMetadata.id = 1L to 2L
            3 -> prepare()
            4 -> { player.fail = true; tap(950); player.fail = false }
        }
        check(tap(950) && player.seeks.last() == 130_000L && seconds() == 10)
    }
}

private fun pressureChecks() {
    val method = CleanPlayback.javaClass.getDeclaredMethod("probePlaying", Long::class.javaPrimitiveType, File::class.java)
    method.isAccessible = true
    fun probe(read: () -> Array<String>?): Any {
        val token = CleanPlayback.field(CleanPlayback, "generation")
        val dir = object : File("synthetic") { override fun list() = read() }
        return method.invoke(CleanPlayback, token, dir)
    }
    val full = Array(1024) { it.toString() }
    check(probe { null } == PlaybackPressure.Probe.UNAVAILABLE)
    check(probe { arrayOf("unknown") } == PlaybackPressure.Probe.UNAVAILABLE)
    var reads = 0
    check(probe { if (++reads == 1) full else null } == PlaybackPressure.Probe.UNAVAILABLE)
    check(probe { arrayOf("1") } == PlaybackPressure.Probe.COMPLETE)
    for (next in listOf(core, Core())) {
        check(probe { prepare(next); full } == PlaybackPressure.Probe.CANCELLED)
        check(CleanPlayback.storyPreloadWindow() == 2)
    }
}

fun main() {
    prepare()
    timers()
    gestures()
    pressureChecks()
    println("Playback hooks passed")
}
