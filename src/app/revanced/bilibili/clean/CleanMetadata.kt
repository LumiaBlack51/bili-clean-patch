package app.revanced.bilibili.clean

import android.app.Activity
import android.util.Log
import androidx.annotation.Keep
import app.revanced.bilibili.patches.main.ApplicationDelegate
import com.bapis.bilibili.app.playerunite.v1.PlayViewUniteReply
import com.bapis.bilibili.playershared.BizType
import com.bilibili.lib.moss.api.MossResponseHandler
import java.lang.ref.WeakReference
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy

/** Observe the same playback reply that provides the active UGC media URL. */
object CleanMetadata {
    class Media(val aid: Long, val cid: Long, val audio: List<String>) { val identity = aid to cid }
    // A new slot invalidates every earlier request for this Activity, even on A -> B -> A.
    private class Slot(var media: Media? = null) {
        val token = Any()
        var pending = media == null
    }
    private val identities = java.util.WeakHashMap<Activity, Slot>()
    fun session(owner: Activity): Any? = synchronized(identities) { identities[owner]?.token }
    fun current(owner: Activity): Pair<Long, Long>? = media(owner)?.identity
    fun media(owner: Activity): Media? = synchronized(identities) { identities[owner]?.media }

    // The portrait overlay reuses the detail player and can receive no new playback reply.
    // Do not overwrite a different part or a pending request on the incoming page.
    fun transfer(previous: Activity, next: Activity): Boolean = synchronized(identities) {
        val item = identities[previous]?.media ?: return@synchronized false
        val incoming = identities[next]
        if (incoming != null) return@synchronized incoming.media?.identity == item.identity
        identities[next] = Slot(item)
        true
    }

    @Keep @JvmStatic fun wrap(request: Any, handler: Any?): Any? {
        if (handler == null || request.javaClass.name !=
            "com.bapis.bilibili.app.playerunite.v1.PlayViewUniteReq") return null
        val activity = ApplicationDelegate.getTopActivity() ?: return null
        val page = WeakReference(activity)
        val slot = Slot()
        synchronized(identities) { identities[activity] = slot }
        return Proxy.newProxyInstance(handler.javaClass.classLoader,
            arrayOf(MossResponseHandler::class.java)) { _, method, args ->
            if (method.name == "onCompleted" || method.name == "onError") {
                // A completed request without a usable reply must still block a cross-part
                // transfer. Only a new request can replace that slot.
                synchronized(identities) { slot.pending = false }
            } else if (method.name == "onNext" || method.name == "onNextForAck") {
                try {
                    val reply = args?.firstOrNull() as? PlayViewUniteReply
                    val owner = page.get()
                    // The reply belongs to the requesting page even while another page
                    // covers it. CleanRuntime checks foreground ownership before use.
                    if (reply != null && owner != null && !owner.isDestroyed && !owner.isFinishing) {
                        val arc = reply.playArc
                        if (arc.videoType == BizType.BIZ_TYPE_UGC && arc.aid > 0 && arc.cid > 0) {
                            // Borrow only the public audio URLs supplied for this playback.
                            // Never retain the reply or pass its playback session to the worker.
                            val urls = runCatching {
                                val track = reply.vodInfo.dashAudioList
                                    .filter { it.bandwidth > 0 && it.baseUrl.isNotBlank() }
                                    .minByOrNull { it.bandwidth }
                                if (track == null) emptyList() else
                                    (listOf(track.baseUrl) + track.backupUrlList.take(2)).distinct()
                                        .map { it.replaceFirst(Regex("^http://"), "https://") }
                            }.getOrDefault(emptyList())
                            val item = Media(arc.aid, arc.cid, urls)
                            // Parsing may overlap another request. Check and publish atomically.
                            val accepted = synchronized(identities) {
                                if (identities[owner] !== slot || !slot.pending ||
                                    owner.isDestroyed || owner.isFinishing) return@synchronized false
                                slot.media = item
                                true
                            }
                            if (accepted) Log.i("BiliClean", "play-metadata aid=${arc.aid} cid=${arc.cid} type=${arc.videoType}")
                        }
                    }
                } catch (failure: Throwable) {
                    Log.w("BiliClean", "metadata-unavailable type=${failure.javaClass.simpleName}")
                }
            }
            // Always deliver the host callback, including stale and unrecognised replies.
            try { method.invoke(handler, *(args ?: emptyArray())) }
            catch (error: InvocationTargetException) { throw error.targetException }
        }
    }
}
