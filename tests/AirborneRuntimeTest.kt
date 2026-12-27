@file:Suppress("UNUSED_PARAMETER")
package app.revanced.bilibili.clean

import android.app.Activity
import android.os.Handler
import android.os.SystemClock
import android.view.View
import app.revanced.bilibili.clean.SkipEngine.Mode
import app.revanced.bilibili.clean.SkipEngine.Segment
import app.revanced.bilibili.patches.main.ApplicationDelegate
import app.revanced.bilibili.settings.Settings
import com.bapis.bilibili.app.playerunite.v1.PlayViewUniteReply
import com.bapis.bilibili.app.playerunite.v1.PlayViewUniteReq
import com.bilibili.lib.moss.api.MossResponseHandler
import tv.danmaku.ijk.media.player.IMediaPlayer

object CleanPlayback {
    fun owns(host: Activity, player: IMediaPlayer) = true
    fun enabled() = false
    fun clear() {}
    fun cancelPressureCheck() {}
    fun clearGestureSeek() {}
    fun refresh(a: Activity, m: IMediaPlayer, playing: Boolean) {}
    fun checkPlaying(a: Activity, m: IMediaPlayer) {}
}
object CleanStoryLandscape { fun paused(a: Activity) {} }
object AirborneConfigDialog { fun show(a: Activity) {} }
class AirborneUi {
    companion object { var shown = emptyList<Segment>() }
    fun isScrubbing() = false
    fun clear() { shown = emptyList() }
    fun update(a: Activity, marks: List<Segment>, duration: Long, local: Boolean = false): Boolean {
        shown = marks
        return false
    }
}
object Offline {
    val jobs = ArrayDeque<() -> Unit>()
    val addresses = mutableListOf<String>()
    var reply = emptyList<Segment>()
    fun execute(job: () -> Unit) { jobs.addLast(job) }
    fun deliver(vararg result: Segment) { reply = result.toList(); jobs.removeFirst()() }
    fun read(host: String): List<Segment> { addresses += host; return reply }
}
object LocalSponsor {
    class Job(val current: () -> Boolean, val advancing: () -> Boolean, val finish: (List<Segment>?) -> Unit)
    val jobs = mutableListOf<Job>()
    fun submit(context: Any, bvid: String, cid: Long, duration: Long, urls: List<String>,
               current: () -> Boolean, advancing: () -> Boolean, finish: (List<Segment>?) -> Unit) {
        jobs += Job(current, advancing, finish)
    }
}

private class Call : MossResponseHandler {
    val handler = CleanMetadata.wrap(PlayViewUniteReq(), this) as MossResponseHandler
    private var received = 0
    private var completed = 0
    override fun onNext(reply: PlayViewUniteReply) { received++ }
    override fun onNextForAck(reply: PlayViewUniteReply) { received++ }
    override fun onCompleted() { completed++ }
    override fun onError() {}
    fun send(cid: Long, ack: Boolean = false) {
        val reply = PlayViewUniteReply(170001, cid)
        if (ack) handler.onNextForAck(reply) else handler.onNext(reply)
        handler.onCompleted()
        check(received == 1 && completed == 1)
    }
}

private fun metadata() {
    for (ack in listOf(false, true)) {
        val a = Activity()
        val b = Activity()
        ApplicationDelegate.top = a
        val call = Call()
        val token = checkNotNull(CleanMetadata.session(a))
        ApplicationDelegate.top = b
        call.send(9001, ack)
        check(CleanMetadata.current(b) == null)
        ApplicationDelegate.top = a
        check(CleanMetadata.session(a) === token && CleanMetadata.current(a) == (170001L to 9001L))
        check(CleanMetadata.transfer(a, Activity()))
        val stale = Call()
        Call().send(9002)
        stale.send(9003)
        check(CleanMetadata.current(a)?.second == 9002L && CleanMetadata.session(a) !== token)
        ApplicationDelegate.top = b
        val pending = Call()
        check(!CleanMetadata.transfer(a, b))
        pending.handler.onError()
        pending.send(9004)
        check(CleanMetadata.current(b) == null && !CleanMetadata.transfer(a, b))
        val destroyed = Call()
        b.isDestroyed = true
        destroyed.send(9005)
        check(CleanMetadata.current(b) == null)
    }
}

private val ad = Segment("ad", 20000, 45000)
private val intro = Segment("intro", 20000, 45000, "intro", "skip")
private var nextPart = 10000L
private class Video(mode: Mode, source: String = AirborneSources.PRIMARY, identified: Boolean = true) {
    val host = Activity()
    val player = IMediaPlayer()
    init {
        Offline.jobs.clear()
        Offline.addresses.clear()
        LocalSponsor.jobs.clear()
        Settings.local = true
        ApplicationDelegate.top = host
        CleanRuntime.resumed(host)
        AirborneConfig.saveSource(host, source)
        AirborneConfig.save(host, "sponsor", mode)
        if (identified) Call().send(++nextPart)
        CleanRuntime.onPrepared(player)
    }
    fun advance(steps: Int = 20) {
        repeat(steps) { player.currentPosition += 200; Handler.tick() }
    }
    fun drag() {
        player.currentPosition = 23000
        CleanRuntime.viewerSeek(player, 23000)
    }
}

private fun replay() {
    for (case in listOf("early", "after", "paused", "natural", "changed", "unknown")) {
        val v = Video(Mode.ALWAYS, identified = case != "unknown")
        SystemClock.now += 300
        if (case in listOf("early", "changed", "unknown")) v.drag()
        if (case in listOf("changed", "unknown")) Call().send(9002)
        if (case == "natural") v.player.currentPosition = 23000
        if (case == "paused") v.player.isPlaying = false
        Handler.tick()
        if (case == "after") v.drag()
        if (case == "paused") {
            check(Handler.next == null && Offline.jobs.isEmpty())
            SystemClock.now += 3000
            v.drag()
            v.player.isPlaying = true
            Handler.tick()
        }
        v.advance(8)
        Offline.deliver(ad)
        v.advance()
        val expected = if (case in listOf("natural", "changed", "unknown")) listOf(45000L) else emptyList()
        check(v.player.requests == expected) { "replay: $case" }
    }
}

private fun once() {
    for (change in listOf("switch", "mirror", "policy", "part", "session")) {
        val v = Video(Mode.ONCE)
        AirborneConfig.save(v.host, "intro", Mode.ONCE)
        v.player.currentPosition = 19900
        Handler.tick()
        Offline.deliver(intro)
        v.advance()
        check(v.player.requests == listOf(45000L))
        when (change) {
            "switch" -> Settings.local = false
            "mirror" -> AirborneConfig.saveSource(v.host, AirborneSources.BACKUP)
            "policy" -> AirborneConfig.save(v.host, "sponsor", Mode.SHOW)
            "part" -> Call().send(9002)
            "session" -> { CleanRuntime.destroyed(v.host); CleanRuntime.onPrepared(v.player) }
        }
        Handler.tick()
        Offline.deliver(intro)
        v.drag()
        v.advance()
        val expected = if (change in listOf("part", "session")) 2 else 1
        check(v.player.requests.size == expected) { "ONCE: $change" }
    }
}

private fun manual() {
    for (change in listOf("video", "mirror", "same")) {
        val v = Video(Mode.MANUAL)
        v.player.currentPosition = 24100
        Handler.tick()
        v.player.isPlaying = false
        Handler.tick()
        Offline.deliver(ad)
        val button = v.host.root.children.single()
        val oldClick = checkNotNull(button.click)
        check(button.visibility == View.VISIBLE && Handler.next == null)
        if (change == "same") {
            oldClick()
            check(v.player.requests == listOf(45000L))
            continue
        }
        v.player.currentPosition = 27600
        if (change == "video") Call().send(9002)
        else v.host.getSharedPreferences("", 0).entries["source"] = AirborneSources.BACKUP
        oldClick() // a tap before the next poll must validate the live selection
        CleanRuntime.signal(v.player, true)
        Handler.tick()
        oldClick()
        check(v.player.requests.isEmpty() && button.visibility == View.GONE && button.click == null)
        check(AirborneUi.shown.isEmpty() && Handler.next == null)
    }
    val v = Video(Mode.MANUAL)
    v.player.currentPosition = 24100
    Handler.tick()
    v.player.isPlaying = false
    Handler.tick()
    AirborneConfig.saveSource(v.host, AirborneSources.BACKUP)
    Offline.deliver(ad)
    Handler.tick()
    check(v.host.root.children.isEmpty() && Handler.next == null)
}

private fun analysis() {
    val primary = AirborneSources.PRIMARY
    val backup = AirborneSources.BACKUP
    val legacy = AirborneSources.LEGACY
    for ((source, expected) in listOf(primary to listOf(primary, backup), backup to listOf(backup, primary),
        legacy to listOf(legacy, primary, backup), AirborneSources.AUTO to listOf(primary, backup))) {
        val v = Video(Mode.SHOW, source)
        Handler.tick()
        Offline.deliver()
        v.advance()
        check(LocalSponsor.jobs.isEmpty())
        check(Offline.addresses == if (source == AirborneSources.AUTO) expected else listOf(source))
        Offline.addresses.clear()
        AirborneConfig.save(v.host, "sponsor", Mode.ONCE)
        Handler.tick()
        Offline.deliver()
        v.advance()
        check(Offline.addresses == expected)
        val job = LocalSponsor.jobs.single()
        check(job.current() && job.advancing())
        AirborneConfig.save(v.host, "sponsor", Mode.DISABLED)
        check(!job.current() && !job.advancing())
        job.finish(listOf(ad))
        Handler.tick()
        Offline.deliver()
        v.advance()
        check(AirborneUi.shown.isEmpty() && LocalSponsor.jobs.size == 1)
    }
    val v = Video(Mode.ONCE, legacy)
    Settings.local = false
    Handler.tick()
    Offline.deliver()
    v.advance()
    check(Offline.addresses == listOf(legacy) && LocalSponsor.jobs.isEmpty())
}

fun main() {
    metadata()
    replay()
    once()
    manual()
    analysis()
    println("PASS")
}
