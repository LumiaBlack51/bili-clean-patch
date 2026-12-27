@file:Suppress("UNUSED_PARAMETER")
import java.lang.ref.WeakReference
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

object Looper { fun getMainLooper() = this }
class Handler(looper: Looper) {
    fun postDelayed(r: Runnable, delay: Long) = queue.add(r)
    fun removeCallbacks(r: Runnable) { queue.removeAll { it === r } }
}
val queue = mutableListOf<Runnable>()
fun drain() {
    repeat(10) { if (queue.isEmpty()) return else queue.removeAt(0).run() }
    error("unbounded polling")
}
object CleanPlayback {
    var enabled = true
    var checked = 0L
    var download = -1L
    fun prefs() = this
    fun edit() = this
    fun apply() {}
    fun getBoolean(key: String, default: Boolean) = enabled
    fun getLong(key: String, default: Long) = if (key == "update_checked") checked else download
    fun putBoolean(key: String, value: Boolean) = also { enabled = value }
    fun remove(key: String) = also { download = -1 }
}
object Context { const val DOWNLOAD_SERVICE = "download" }
class Activity {
    var isDestroyed = false
    var isFinishing = false
    var launches = 0
    fun startActivity(intent: Intent) { launches++ }
    fun getSystemService(key: String): Any = service
}
class Intent(action: Int) {
    companion object { const val ACTION_VIEW = 1; const val FLAG_GRANT_READ_URI_PERMISSION = 2; const val FLAG_ACTIVITY_NEW_TASK = 4 }
    fun setDataAndType(uri: String, mime: String) = this
    fun addFlags(flags: Int) = this
}
object Toast {
    const val LENGTH_LONG = 1
    var count = 0
    fun makeText(a: Activity, s: String, time: Int) = this
    fun show() { count++ }
}
val service = DownloadManager()
class DownloadManager : AutoCloseable {
    companion object { const val COLUMN_STATUS = 0; const val STATUS_SUCCESSFUL = 8; const val STATUS_FAILED = 16 }
    class Query { fun setFilterById(id: Long) = also { check(id == CleanPlayback.download) } }
    var status = 2
    var missing = 0
    var reads = 0
    fun query(q: Query) = this
    fun moveToFirst() = true
    fun getColumnIndexOrThrow(key: Int) = key
    fun getInt(index: Int) = status
    override fun close() {}
    fun getUriForDownloadedFile(id: Long): String? {
        reads++
        return if (missing-- > 0) null else "content://download/$id"
    }
}

fun main() {
    val a = Activity()
    val b = Activity()
    val failures = mutableListOf<String>()
    fun verify(value: Boolean, label: String) { if (!value) failures.add(label) }
    with(CleanUpdate) {
        resumed(a)
        setAutomatic(false)
        drain()
        verify(checks == 0, "disabled check ran")
        CleanPlayback.checked = 0
        checks = 0
        setAutomatic(true)
        resumed(a)
        check(a, true)
        drain()
        verify(checks == 1, "rechecked after manual success")
        CleanPlayback.checked = 0
        checks = 0
        resumed(a)
        a.isDestroyed = true
        drain()
        verify(checks == 0, "destroyed activity")
        a.isDestroyed = false
        setAutomatic(false)
        setAutomatic(true)
        resumed(a)
        resumed(a)
        drain()
        verify(checks == 1, "re-enable lost or duplicated a check")
        setAutomatic(false)
        for (destroy in listOf(true, false)) {
            a.isDestroyed = false
            service.status = 2
            CleanPlayback.download = 7
            resumed(a)
            resumed(b)
            a.isDestroyed = destroy
            service.status = DownloadManager.STATUS_SUCCESSFUL
            drain()
            verify(a.launches == 0 && b.launches == 1 && CleanPlayback.download == -1L,
                   "wrong installer host after switch (destroy=$destroy)")
            a.launches = 0
            b.launches = 0
        }
        service.missing = 1
        CleanPlayback.download = 8
        resumed(b)
        drain()
        verify(b.launches == 1 && CleanPlayback.download == -1L, "temporary null URI")
        service.missing = 100
        service.reads = 0
        CleanPlayback.download = 9
        resumed(b)
        drain()
        verify(service.reads in 2..5 && Toast.count == 1 && CleanPlayback.download == -1L,
               "missing URI did not end with visible fallback")
        service.status = 2
        service.missing = 0
        CleanPlayback.download = 10
        resumed(b)
        paused(b)
        service.status = DownloadManager.STATUS_SUCCESSFUL
        drain()
        verify(b.launches == 1 && CleanPlayback.download == 10L, "opened in background")
        resumed(b)
        verify(b.launches == 2 && CleanPlayback.download == -1L, "lost completed download")
        service.status = 2
        CleanPlayback.download = 11
        resumed(b)
        CleanPlayback.download = 12
        service.status = DownloadManager.STATUS_SUCCESSFUL
        resumed(b)
        drain()
        verify(b.launches == 3 && CleanPlayback.download == -1L, "old poll blocked a new download")
    }
    check(failures.isEmpty()) { failures.joinToString() }
    println("Update tests passed")
}
