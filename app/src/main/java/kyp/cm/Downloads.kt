package kyp.cm

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

enum class DState { QUEUED, RUNNING, PAUSED, DONE, FAILED, CANCELED }

class DRecord(val id: Long, val url: String, val referer: String, val kind: MediaKind, var name: String) {
    @Volatile var state = DState.QUEUED
    @Volatile var total = -1L
    @Volatile var done = 0L
    @Volatile var segMode = false
    @Volatile var error = ""
    @Volatile var outUri = ""
    var created = System.currentTimeMillis()

    fun percent(): Int = if (total > 0) ((done * 100) / total).toInt().coerceIn(0, 100) else -1

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("url", url).put("ref", referer).put("kind", kind.name).put("name", name)
        .put("state", state.name).put("total", total).put("done", done).put("seg", segMode)
        .put("err", error).put("out", outUri).put("created", created)

    companion object {
        fun fromJson(o: JSONObject): DRecord {
            val r = DRecord(
                o.getLong("id"), o.getString("url"), o.optString("ref"),
                try { MediaKind.valueOf(o.optString("kind")) } catch (e: Exception) { MediaKind.FILE },
                o.optString("name", "media")
            )
            r.state = try { DState.valueOf(o.optString("state")) } catch (e: Exception) { DState.FAILED }
            r.total = o.optLong("total", -1)
            r.done = o.optLong("done", 0)
            r.segMode = o.optBoolean("seg", false)
            r.error = o.optString("err")
            r.outUri = o.optString("out")
            r.created = o.optLong("created", System.currentTimeMillis())
            return r
        }
    }
}

object DownloadRepo {
    private val items = ArrayList<DRecord>()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())
    private val seq = AtomicLong(System.currentTimeMillis())
    private var file: File? = null

    fun newId() = seq.incrementAndGet()

    fun load(ctx: Context) {
        val f = File(ctx.filesDir, "downloads.json")
        file = f
        if (!f.exists()) return
        try {
            val arr = JSONArray(f.readText())
            synchronized(items) {
                items.clear()
                for (i in 0 until arr.length()) {
                    val r = DRecord.fromJson(arr.getJSONObject(i))
                    if (r.state == DState.RUNNING || r.state == DState.QUEUED) r.state = DState.PAUSED
                    items.add(r)
                }
            }
        } catch (_: Exception) {
        }
    }

    fun all(): List<DRecord> = synchronized(items) { items.sortedByDescending { it.created } }
    fun get(id: Long): DRecord? = synchronized(items) { items.firstOrNull { it.id == id } }
    fun runningCount(): Int = synchronized(items) { items.count { it.state == DState.RUNNING } }

    fun add(r: DRecord) {
        synchronized(items) { items.add(r) }
        changed(true)
    }

    fun remove(id: Long) {
        synchronized(items) { items.removeAll { it.id == id } }
        changed(true)
    }

    fun changed(persist: Boolean) {
        if (persist) save()
        main.post { listeners.forEach { it() } }
    }

    @Synchronized
    private fun save() {
        val f = file ?: return
        val arr = JSONArray()
        synchronized(items) { items.forEach { arr.put(it.toJson()) } }
        try {
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(arr.toString())
            tmp.renameTo(f)
        } catch (_: Exception) {
        }
    }

    fun addListener(l: () -> Unit) = listeners.add(l)
    fun removeListener(l: () -> Unit) = listeners.remove(l)
}

class StopSignal : Exception()

class DownloadService : Service() {

    data class Req(val url: String, val referer: String, val kind: MediaKind, val name: String)

    companion object {
        private val flags = ConcurrentHashMap<Long, String>()
        private val running = ConcurrentHashMap<Long, Future<*>>()

        fun tmpDir(ctx: Context, id: Long) = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "tmp/$id")

        fun start(ctx: Context) = ContextCompat.startForegroundService(ctx, Intent(ctx, DownloadService::class.java))

        fun enqueue(ctx: Context, reqs: List<Req>) {
            for (q in reqs) DownloadRepo.add(DRecord(DownloadRepo.newId(), q.url, q.referer, q.kind, q.name))
            start(ctx)
        }

        fun pause(id: Long) {
            val r = DownloadRepo.get(id) ?: return
            if (running.containsKey(id)) flags[id] = "pause"
            else if (r.state == DState.QUEUED) {
                r.state = DState.PAUSED; DownloadRepo.changed(true)
            }
        }

        fun resume(ctx: Context, id: Long) {
            val r = DownloadRepo.get(id) ?: return
            if (running.containsKey(id)) return
            r.state = DState.QUEUED
            r.error = ""
            DownloadRepo.changed(true)
            start(ctx)
        }

        fun cancel(ctx: Context, id: Long) {
            val r = DownloadRepo.get(id) ?: return
            if (running.containsKey(id)) flags[id] = "cancel"
            else if (r.state != DState.DONE) {
                r.state = DState.CANCELED
                tmpDir(ctx, id).deleteRecursively()
                DownloadRepo.changed(true)
            }
        }

        fun delete(ctx: Context, id: Long) {
            if (running.containsKey(id)) flags[id] = "cancel"
            tmpDir(ctx, id).deleteRecursively()
            DownloadRepo.remove(id)
        }
    }

    private lateinit var pool: ExecutorService
    private val handler = Handler(Looper.getMainLooper())
    private val nm by lazy { getSystemService(NotificationManager::class.java) }
    private var ticks = 0
    private var lastBytes = -1L
    private var speed = 0.0

    private val tick = object : Runnable {
        override fun run() {
            ticks++
            measureSpeed()
            updateNotification()
            DownloadRepo.changed(ticks % 5 == 0)
            handler.postDelayed(this, 1000)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        pool = Executors.newCachedThreadPool()
        goForeground()
        handler.postDelayed(tick, 1000)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        goForeground()
        pump()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacks(tick)
        pool.shutdownNow()
        super.onDestroy()
    }

    private fun measureSpeed() {
        val act = DownloadRepo.all().filter { it.state == DState.RUNNING && !it.segMode }
        val bytes = act.sumOf { it.done }
        if (act.isNotEmpty() && lastBytes >= 0 && bytes >= lastBytes) {
            val now = (bytes - lastBytes).toDouble()
            speed = if (speed <= 0) now else speed * 0.8 + now * 0.2
            if (ticks % 5 == 0 && speed > 10_000) Prefs.setLong(this, "avgSpeed", speed.toLong())
        }
        lastBytes = if (act.isEmpty()) -1L else bytes
    }

    private fun goForeground() {
        startForeground(1, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    private fun buildNotification(): Notification {
        val act = DownloadRepo.all().filter { it.state == DState.RUNNING }
        val pcts = act.map { it.percent() }.filter { it >= 0 }
        val pct = if (pcts.isNotEmpty()) pcts.sum() / pcts.size else -1
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, DownloadsActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val b = NotificationCompat.Builder(this, App.CH_PROGRESS)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(if (act.isEmpty()) "Kyp CM" else tr("Mengunduh ${act.size} file", "Downloading ${act.size} file(s)"))
            .setContentText(act.firstOrNull()?.name ?: tr("Menyiapkan…", "Preparing…"))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(pi)
        if (act.isNotEmpty()) b.setProgress(100, maxOf(pct, 0), pct < 0)
        return b.build()
    }

    private fun updateNotification() {
        try { nm.notify(1, buildNotification()) } catch (_: Exception) { }
    }

    @Synchronized
    private fun pump() {
        val max = Prefs.parallel(this).coerceIn(1, 5)
        for (r in DownloadRepo.all().sortedBy { it.created }) {
            if (running.size >= max) break
            if (r.state == DState.QUEUED && !running.containsKey(r.id)) {
                r.state = DState.RUNNING
                flags.remove(r.id)
                running[r.id] = pool.submit(Runnable { runTask(r) })
            }
        }
        DownloadRepo.changed(true)
        if (running.isEmpty()) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun runTask(r: DRecord) {
        try {
            val file = when (r.kind) {
                MediaKind.HLS -> hlsTask(r)
                MediaKind.DASH -> throw IOException(tr("Format DASH belum didukung di versi ini", "DASH format is not supported yet"))
                else -> fileTask(r)
            }
            checkStop(r.id)
            publish(r, file)
            r.state = DState.DONE
            r.error = ""
            notifyDone(r)
        } catch (t: Throwable) {
            val stop = t is StopSignal || t.cause is StopSignal
            if (stop) {
                if (flags[r.id] == "cancel") {
                    r.state = DState.CANCELED
                    tmpDir(this, r.id).deleteRecursively()
                } else r.state = DState.PAUSED
            } else {
                r.state = DState.FAILED
                r.error = t.message ?: t.javaClass.simpleName
                notifyFailed(r)
            }
        } finally {
            flags.remove(r.id)
            running.remove(r.id)
            DownloadRepo.changed(true)
            handler.post { pump() }
        }
    }

    private fun checkStop(id: Long) {
        if (flags.containsKey(id)) throw StopSignal()
    }

    private fun <T> retry(times: Int = 3, block: () -> T): T {
        var last: IOException? = null
        repeat(times) { n ->
            try {
                return block()
            } catch (e: IOException) {
                last = e
                Thread.sleep(1000L * (n + 1))
            }
        }
        throw last ?: IOException(tr("Gagal", "Failed"))
    }

    private fun copy(inp: InputStream, o: OutputStream, r: DRecord, stop: () -> Unit) {
        val buf = ByteArray(64 * 1024)
        while (true) {
            stop()
            val n = inp.read(buf)
            if (n < 0) break
            o.write(buf, 0, n)
            synchronized(r) { r.done += n }
        }
    }

    // ---------- Direct file (multi-part) ----------

    private fun fileTask(r: DRecord): File {
        val dir = tmpDir(this, r.id).apply { mkdirs() }
        val p = retry { Net.probe(r.url, r.referer) }
        if (p.type?.startsWith("text/html") == true) throw IOException(tr("Link ini halaman web, bukan file media", "This link is a web page, not a media file"))
        r.segMode = false
        r.total = p.total
        val meta = File(dir, "meta")
        val threads = meta.takeIf { it.exists() }?.readText()?.trim()?.toIntOrNull()
            ?: (if (p.ranges && p.total > 2_000_000) Prefs.threads(this).coerceIn(1, 8) else 1)
                .also { meta.writeText(it.toString()) }
        val out = File(dir, "out.bin")
        val stop = { checkStop(r.id) }

        if (threads <= 1) {
            retry {
                var have = if (p.ranges) out.length() else 0L
                val c = Net.open(r.url, r.referer, if (have > 0) "bytes=$have-" else null)
                try {
                    val code = c.responseCode
                    if (code >= 400) throw IOException("HTTP $code")
                    if (have > 0 && code != 206) have = 0
                    r.done = have
                    c.inputStream.use { inp -> FileOutputStream(out, have > 0).use { o -> copy(inp, o, r, stop) } }
                } finally {
                    c.disconnect()
                }
            }
            if (r.total > 0 && out.length() < r.total) throw IOException(tr("Unduhan terputus, coba lanjutkan", "Download interrupted, try resuming"))
            r.total = out.length()
            return out
        }

        val total = p.total
        val chunk = total / threads
        val parts = (0 until threads).map { i ->
            val s = i * chunk
            val e = if (i == threads - 1) total - 1 else s + chunk - 1
            Triple(i, s, e)
        }
        r.done = parts.sumOf { (i, s, e) -> minOf(File(dir, "p$i").length(), e - s + 1) }
        val abort = AtomicBoolean(false)
        val partStop = {
            if (abort.get()) throw StopSignal()
            checkStop(r.id)
        }
        val futures = parts.map { (i, s, e) ->
            pool.submit(Callable {
                try {
                    retry { downloadPart(r, File(dir, "p$i"), s, e, partStop) }
                } catch (t: Throwable) {
                    abort.set(true)
                    throw t
                }
            })
        }
        var err: Throwable? = null
        for (f in futures) {
            try {
                f.get()
            } catch (e: ExecutionException) {
                val c = e.cause ?: e
                if (err == null || (err is StopSignal && c !is StopSignal)) err = c
            }
        }
        err?.let { throw it }
        FileOutputStream(out).use { o ->
            for (i in 0 until threads) FileInputStream(File(dir, "p$i")).use { it.copyTo(o, 256 * 1024) }
        }
        for (i in 0 until threads) File(dir, "p$i").delete()
        return out
    }

    private fun downloadPart(r: DRecord, pf: File, s: Long, e: Long, stop: () -> Unit) {
        val need = e - s + 1
        val have = pf.length()
        if (have >= need) return
        val c = Net.open(r.url, r.referer, "bytes=${s + have}-$e")
        try {
            val code = c.responseCode
            if (code != 206) throw IOException(tr("Server tidak mendukung multi-part (HTTP $code)", "Server does not support multi-part (HTTP $code)"))
            c.inputStream.use { inp -> FileOutputStream(pf, true).use { o -> copy(inp, o, r, stop) } }
        } finally {
            c.disconnect()
        }
    }

    // ---------- HLS (m3u8) ----------

    private fun hlsTask(r: DRecord): File {
        var url = r.url
        var text = retry { Net.readText(url, r.referer) }
        if (Hls.isMaster(text)) {
            val v = Hls.variants(url, text)
            if (v.isEmpty()) throw IOException(tr("Playlist kosong", "Empty playlist"))
            url = v.first().url
            text = retry { Net.readText(url, r.referer) }
        }
        val pl = Hls.media(url, text)
        pl.unsupported?.let { throw IOException(it) }
        if (pl.segments.isEmpty()) throw IOException(tr("Tidak ada segmen video", "No video segments"))
        if (!text.contains("#EXT-X-ENDLIST")) throw IOException(tr("Ini siaran langsung (live), belum didukung", "Live streams are not supported yet"))

        val dir = tmpDir(this, r.id)
        val segDir = File(dir, "seg").apply { mkdirs() }
        val total = pl.segments.size
        r.segMode = true
        r.total = total.toLong()
        r.done = (0 until total).count { File(segDir, segName(it)).exists() }.toLong()

        val keys = ConcurrentHashMap<String, ByteArray>()
        val next = AtomicInteger(0)
        val failure = AtomicReference<Throwable?>(null)
        val workers = Prefs.threads(this).coerceIn(1, 8)
        val futures = (0 until workers).map {
            pool.submit(Runnable {
                while (failure.get() == null) {
                    val i = next.getAndIncrement()
                    if (i >= total) break
                    val f = File(segDir, segName(i))
                    if (f.exists()) continue
                    try {
                        checkStop(r.id)
                        val s = pl.segments[i]
                        var data = retry { Net.readBytes(s.url, r.referer) }
                        val k = s.keyUrl
                        if (k != null) {
                            val key = keys[k] ?: retry { Net.readBytes(k, r.referer) }.also { keys[k] = it }
                            data = Hls.decrypt(data, key, Hls.ivFor(s))
                        }
                        val tmp = File(segDir, segName(i) + ".tmp")
                        tmp.writeBytes(data)
                        tmp.renameTo(f)
                        synchronized(r) { r.done++ }
                    } catch (t: Throwable) {
                        failure.compareAndSet(null, t)
                    }
                }
            })
        }
        futures.forEach { it.get() }
        failure.get()?.let { throw it }

        val fmp4 = pl.initUrl != null
        val joined = File(dir, if (fmp4) "joined.mp4" else "joined.ts")
        FileOutputStream(joined).use { o ->
            pl.initUrl?.let { o.write(retry { Net.readBytes(it, r.referer) }) }
            for (i in 0 until total) FileInputStream(File(segDir, segName(i))).use { it.copyTo(o, 256 * 1024) }
        }
        segDir.deleteRecursively()
        r.segMode = false
        if (fmp4) {
            r.total = joined.length(); r.done = r.total
            return joined
        }
        val mp4 = File(dir, "out.mp4")
        val result = if (Remux.tsToMp4(joined, mp4)) {
            joined.delete(); mp4
        } else {
            r.name = r.name.substringBeforeLast('.') + ".ts"; joined
        }
        r.total = result.length(); r.done = r.total
        return result
    }

    private fun segName(i: Int) = String.format("%06d.seg", i)

    // ---------- Save to Download/KypCM ----------

    private fun publish(r: DRecord, file: File) {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, r.name)
            put(MediaStore.Downloads.MIME_TYPE, Util.mime(r.name))
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/KypCM/" + r.kind.folder)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException(tr("Gagal membuat file di folder Download", "Could not create the file in Download"))
        try {
            val os = contentResolver.openOutputStream(uri) ?: throw IOException(tr("Gagal menulis file", "Could not write the file"))
            os.use { o -> FileInputStream(file).use { it.copyTo(o, 256 * 1024) } }
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            contentResolver.update(uri, values, null, null)
        } catch (e: Exception) {
            contentResolver.delete(uri, null, null)
            throw e
        }
        r.outUri = uri.toString()
        tmpDir(this, r.id).deleteRecursively()
    }

    private fun notifyDone(r: DRecord) {
        if (r.kind == MediaKind.IMAGE && !Prefs.bool(this, "nImages", false)) return
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(r.outUri), Util.mime(r.name))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        val pi = PendingIntent.getActivity(
            this, (r.id % 100000).toInt(), view,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        Notifier.event(this, true, 10 + (r.id % 100000).toInt(), tr("Unduhan selesai", "Download complete"), r.name, pi)
    }

    private fun notifyFailed(r: DRecord) {
        val pi = PendingIntent.getActivity(
            this, 3, Intent(this, DownloadsActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        Notifier.event(this, false, 10 + (r.id % 100000).toInt(), tr("Unduhan gagal", "Download failed"), "${r.name} • ${r.error}", pi)
    }
}
