package app.revanced.bilibili.clean

import android.app.Activity
import androidx.annotation.Keep
import app.revanced.bilibili.utils.av2bv
import app.revanced.bilibili.utils.bv2av
import app.revanced.bilibili.utils.bvPattern
import org.json.JSONObject
import java.util.WeakHashMap

/** An explicit Story entry is protected only while its owning screen exists. */
@Keep
object CleanStoryEntry {
    internal data class Selection(val aid: Long, val bvid: String)
    private class Entry(val selection: Selection?, var order: Long)
    private val entries = WeakHashMap<Activity, Entry>()
    private var order = 0L
    private val bv = Regex(bvPattern)

    private fun parse(value: String, bvOnly: Boolean = false): Selection? {
        val isBv = bv.matches(value)
        if (bvOnly && !isBv) return null
        val aid = if (isBv) bv2av(value) else value.removePrefix("av").toLongOrNull() ?: return null
        if (aid <= 0L || aid >= (1L shl 51)) return null
        val canonical = av2bv(aid)
        if (isBv && canonical != value) return null
        return Selection(aid, canonical)
    }

    @JvmStatic fun entered(activity: Activity) {
        // Run before native onCreate can request or consume the first Story response.
        val selection = runCatching {
            val extras = activity.intent?.extras
            fun extra(key: String) = extras?.get(key)?.toString()?.trim().orEmpty()
            // Empty or placeholder route arguments must not mask a later valid ID.
            for (key in listOf("id", "avid", "aid", "bvid")) {
                parse(extra(key), bvOnly = key == "bvid")?.let { return@runCatching it }
            }
            // Cached entry cards can carry the identity without separate route arguments.
            val item = extra("story_item").takeIf { it.isNotEmpty() }?.let { JSONObject(it) }
                ?: return@runCatching null
            item.optJSONObject("player_args")?.optLong("aid")?.let { parse(it.toString()) }
                ?: parse(item.optString("bvid"), bvOnly = true)
        }.getOrNull()
        // A screen with no explicit route also shadows any older screen underneath.
        synchronized(entries) { entries[activity] = Entry(selection, ++order) }
    }

    @JvmStatic fun resumed(activity: Activity) {
        synchronized(entries) { entries[activity]?.order = ++order }
    }

    @JvmStatic fun leaving(activity: Activity) {
        synchronized(entries) { entries.remove(activity) }
    }

    // The hooked getter has no Activity argument. Prefer the latest created/resumed
    // Story screen, including the onCreate window before its first onResume.
    internal fun selection(): Selection? = synchronized(entries) {
        entries.entries.asSequence().filter { !it.key.isFinishing && !it.key.isDestroyed }
            .maxByOrNull { it.value.order }?.value?.selection
    }
}
