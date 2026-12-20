package app.revanced.bilibili.clean

import android.app.ActivityManager
import android.content.Context
import android.content.res.AssetManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.annotation.Keep
import java.io.File
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.function.BooleanSupplier

/** Never run work on the player, UI, or community network executor. */
internal object LocalSponsor {
    private val main = Handler(Looper.getMainLooper())
    private val worker = ThreadPoolExecutor(0, 1, 20, TimeUnit.SECONDS,
        ArrayBlockingQueue<Runnable>(1), { task ->
            Thread({
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND + 4)
                task.run()
            }, "BiliClean-SSN")
        }, ThreadPoolExecutor.DiscardOldestPolicy())
    // Owned by the worker. Store only small lists of intervals, never audio or URLs.
    private val cache = object : LinkedHashMap<String, List<SkipEngine.Segment>>(32, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<SkipEngine.Segment>>) = size > 48
    }

    private fun checkResources(context: Context) {
        val memory = ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java)?.getMemoryInfo(memory)
        check(!memory.lowMemory && memory.availMem > memory.threshold + 256L * 1024 * 1024)
        if (Build.VERSION.SDK_INT >= 29) {
            val power = context.getSystemService(PowerManager::class.java)
            check(power == null || power.currentThermalStatus < PowerManager.THERMAL_STATUS_SEVERE)
        }
    }

    fun submit(context: Context, bvid: String, cid: Long, duration: Long, urls: List<String>,
               current: () -> Boolean, advancing: () -> Boolean,
               complete: (List<SkipEngine.Segment>?) -> Unit) {
        worker.execute {
            if (!current()) return@execute
            val cacheKey = "$bvid:$cid:$duration"
            var nextCheck = 0L
            fun checkpoint() {
                // A missing heartbeat (including buffering or a busy UI thread) stops new work.
                val deadline = SystemClock.elapsedRealtime() + 10000
                while (current() && !advancing()) {
                    if (SystemClock.elapsedRealtime() >= deadline) throw InterruptedIOException()
                    Thread.sleep(150)
                }
                if (!current()) throw InterruptedIOException()
                val now = SystemClock.elapsedRealtime()
                if (now >= nextCheck) {
                    checkResources(context)
                    nextCheck = now + 3000
                }
            }
            val result = try {
                cache[cacheKey]?.also { Log.i("BiliClean", "SSN interval cache hit") } ?: run {
                    checkpoint()
                    require(duration in 6000L..7_200_000L)
                    val file = File.createTempFile("ssn-", ".m4a", context.cacheDir)
                    try {
                        Log.i("BiliClean", "SSN audio download started")
                        download(file, bvid, cid, duration, urls, ::checkpoint)
                        checkpoint()
                        System.loadLibrary("biliclean_ssn")
                        val started = SystemClock.elapsedRealtime()
                        Log.i("BiliClean", "SSN inference started")
                        val currentTask = BooleanSupplier {
                            try { checkpoint(); true } catch (_: Exception) { false }
                        }
                        val accelerated = if (duration >= 35000 && Build.VERSION.SDK_INT >= 31 &&
                            Build.SOC_MODEL in setOf("SM8550", "SM8750")) {
                            runCatching {
                                val lib = context.applicationInfo.nativeLibraryDir
                                if (!File(lib, "libonnxruntime_providers_qnn.so").isFile) return@runCatching null
                                val newer = Build.SOC_MODEL == "SM8750"
                                val stub = if (newer) "libQnnHtpV79Stub.so" else "libQnnHtpV73Stub.so"
                                if (!File(lib, stub).isFile) return@runCatching null
                                val graph = prepareHtp(context, newer, ::checkpoint)
                                checkpoint()
                                SponsorNative.detectHtp(context.assets, file.absolutePath, duration,
                                    currentTask, lib, graph.absolutePath)
                            }.onFailure { Log.w("BiliClean", "HTP preparation: ${it.javaClass.simpleName}") }
                                .getOrNull()
                        } else null
                        val output = accelerated ?: run {
                            checkpoint()
                            Log.i("BiliClean", "SSN backend=CPU")
                            SponsorNative.detect(context.assets, file.absolutePath, duration, currentTask)
                        }
                        check(output != null && output.size % 3 == 0)
                        val intervals = (output.indices step 3).mapNotNull { i ->
                            if (output[i] != 0L) return@mapNotNull null
                            val type = "sponsor"
                            val start = output[i+1]
                            val end = minOf(output[i+2], duration)
                            require(start >= 0 && end > start)
                            SkipEngine.Segment("ssn16:$cid:$type:$start", start, end, type, "skip")
                        }.sortedBy { it.start }
                        Log.i("BiliClean", "SSN inference finished ms=${SystemClock.elapsedRealtime()-started} sponsors=${intervals.size}")
                        if (current()) cache[cacheKey] = intervals
                        intervals
                    } finally {
                        file.delete()
                    }
                }
            } catch (e: Throwable) {
                if (current()) Log.w("BiliClean", "Local detection unavailable: ${e.javaClass.simpleName}")
                null
            }
            if (current()) main.post { if (current()) complete(result) }
        }
    }

    // The HTP provider loads a device-specific sidecar relative to its ONNX context file.
    private fun prepareHtp(context: Context, newer: Boolean, checkpoint: () -> Unit): File {
        val version = if (newer) "sm8750-5dc2b8fd" else "sm8550-504e1209"
        val sizeBytes = if (newer) 116543488L else 116535296L
        val dir = File(context.noBackupFilesDir, "ssn16-$version")
        check(dir.isDirectory || dir.mkdirs())
        for ((name, size) in listOf("hybrid_qnn.bin" to sizeBytes, "hybrid.onnx" to 849L)) {
            val target = File(dir, name)
            if (target.length() == size) continue
            check(dir.usableSpace > size + 32L * 1024 * 1024)
            val tmp = File.createTempFile("ssn", ".part", dir)
            try {
                context.assets.open("ssn/$name").use { input ->
                    tmp.outputStream().use { out ->
                        val buf = ByteArray(262144)
                        while (true) {
                            checkpoint()
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                        }
                    }
                }
                check(tmp.length() == size && tmp.renameTo(target))
            } finally { tmp.delete() }
        }
        return File(dir, "hybrid.onnx")
    }

    // A playback CDN may be unavailable to the secondary HTTPS client. Only ask
    // for the same public UGC part, once, after all of its supplied URLs failed.
    private fun publicAudio(bvid: String, cid: Long, duration: Long, checkpoint: () -> Unit): List<String> {
        if (!bvid.matches(Regex("BV[A-Za-z0-9]{10}")) || cid <= 0) return emptyList()
        checkpoint()
        val endpoint = "https://api.bilibili.com/x/player/playurl?bvid=$bvid&cid=$cid&fnval=16&qn=80"
        val conn = URL(endpoint).openConnection() as HttpURLConnection
        val json = try {
            configure(conn, bvid)
            if (conn.responseCode != 200) return emptyList()
            conn.inputStream.use { input ->
                val body = java.io.ByteArrayOutputStream()
                val buf = ByteArray(8192)
                while (true) {
                    checkpoint()
                    val n = input.read(buf)
                    if (n < 0) break
                    if (body.size() + n > 524288) return emptyList()
                    body.write(buf, 0, n)
                }
                org.json.JSONObject(body.toString("UTF-8"))
            }
        } finally { conn.disconnect() }
        if (json.optInt("code", -1) != 0) return emptyList()
        val data = json.optJSONObject("data") ?: return emptyList()
        val length = data.optLong("timelength")
        if (length <= 0 || kotlin.math.abs(length - duration) > 3000) return emptyList()
        val audio = data.optJSONObject("dash")?.optJSONArray("audio") ?: return emptyList()
        val track = (0 until audio.length()).mapNotNull { audio.optJSONObject(it) }
            .filter { it.optString("codecs").startsWith("mp4a") && it.optLong("bandwidth") > 0 }
            .minByOrNull { it.optLong("bandwidth") } ?: return emptyList()
        val backup = track.optJSONArray("backupUrl") ?: track.optJSONArray("backup_url")
        val urls = mutableListOf(track.optString("baseUrl", track.optString("base_url")))
        if (backup != null) for (i in 0 until minOf(2, backup.length())) urls.add(backup.optString(i))
        return urls.filter { it.isNotBlank() }.map { it.replaceFirst(Regex("^http://"), "https://") }.distinct()
    }

    private fun configure(conn: HttpURLConnection, bvid: String) {
        conn.connectTimeout = 4500
        conn.readTimeout = 5000
        conn.instanceFollowRedirects = false
        conn.useCaches = false
        conn.setRequestProperty("User-Agent", "BiliCleanPatch/${CleanUpdate.VERSION} (Android)")
        conn.setRequestProperty("Referer", "https://www.bilibili.com/video/$bvid/")
        conn.setRequestProperty("Accept-Encoding", "identity")
    }

    private fun download(file: File, bvid: String, cid: Long, duration: Long, urls: List<String>, checkpoint: () -> Unit) {
        val limit = 64L * 1024 * 1024
        check(file.usableSpace > limit + 32L * 1024 * 1024)
        val sources = sequence {
            yieldAll(urls.take(3))
            checkpoint()
            Log.i("BiliClean", "SSN checking alternative public audio for same part")
            yieldAll(publicAudio(bvid, cid, duration, checkpoint))
        }
        for (address in sources.distinct()) {
            checkpoint()
            val url = runCatching { URL(address) }.getOrNull() ?: continue
            if (url.protocol != "https" || url.userInfo != null || url.port !in listOf(-1, 443) ||
                !listOf(".bilivideo.com", ".bilivideo.cn", ".bilivideo.net", ".akamaized.net")
                    .any { url.host.endsWith(it, true) }) continue
            val conn = url.openConnection() as HttpURLConnection
            try {
                configure(conn, bvid)
                conn.setRequestProperty("Range", "bytes=0-")
                val status = conn.responseCode
                if (status !in listOf(200, 206)) {
                    Log.i("BiliClean", "SSN audio status=$status")
                    continue
                }
                val expected = if (status == 206) {
                    val range = conn.getHeaderField("Content-Range") ?: continue
                    val match = Regex("bytes 0-([0-9]+)/([0-9]+)").matchEntire(range) ?: continue
                    val size = match.groupValues[2].toLongOrNull() ?: continue
                    if (match.groupValues[1].toLongOrNull() != size - 1) continue
                    size
                } else conn.contentLengthLong
                if (expected > limit) continue
                conn.inputStream.use { input ->
                    file.outputStream().use { out ->
                        val bytes = ByteArray(16384)
                        var count = 0L
                        var batch = 0
                        var start = SystemClock.elapsedRealtime()
                        while (true) {
                            checkpoint()
                            val n = input.read(bytes)
                            if (n < 0) break
                            count += n
                            check(count <= limit)
                            out.write(bytes, 0, n)
                            batch += n
                            if (batch >= 32768) {
                                // Cap this secondary stream at about 192 KiB/s.
                                val wait = batch * 1000L / 196608 - (SystemClock.elapsedRealtime() - start)
                                if (wait > 0) Thread.sleep(wait)
                                batch = 0
                                start = SystemClock.elapsedRealtime()
                            }
                        }
                        if (count > 0 && (expected < 0 || count == expected)) return
                    }
                }
            } catch (failure: java.io.IOException) {
                checkpoint()
                Log.i("BiliClean", "SSN audio transport=${failure.javaClass.simpleName}")
            } finally {
                conn.disconnect()
            }
        }
        throw java.io.IOException("No complete low bitrate audio")
    }
}

@Keep
internal object SponsorNative {
    @JvmStatic external fun detectHtp(assets: AssetManager, audio: String, duration: Long,
                                      running: BooleanSupplier, libDir: String, graph: String): LongArray?
    @JvmStatic external fun detect(assets: AssetManager, audio: String, duration: Long,
                                    running: BooleanSupplier): LongArray?
}
