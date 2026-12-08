package kyp.cm

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.webkit.CookieManager
import android.webkit.MimeTypeMap
import android.widget.ImageView
import androidx.appcompat.app.AppCompatDelegate
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Prefs.applyTheme(this)
        L.refresh(this)
        DownloadRepo.load(this)
        HistoryRepo.load(this)
        createChannels(this)
    }

    companion object {
        const val CH_PROGRESS = "progress"
        const val CH_BUBBLE = "bubble"

        fun createChannels(c: Context) {
            val nm = c.getSystemService(NotificationManager::class.java)
            try { nm.deleteNotificationChannel("done") } catch (_: Exception) { }
            nm.createNotificationChannel(NotificationChannel(CH_PROGRESS, tr("Progres unduhan", "Download progress"), NotificationManager.IMPORTANCE_LOW))
            nm.createNotificationChannel(NotificationChannel(CH_BUBBLE, tr("Bubble melayang", "Floating bubble"), NotificationManager.IMPORTANCE_MIN))
            // Sound and vibration are played by the app itself so they stay customizable.
            for ((id, imp, name) in listOf(
                Triple(Notifier.CH_HI, NotificationManager.IMPORTANCE_HIGH, tr("Unduhan selesai/gagal (pop-up)", "Download done/failed (pop-up)")),
                Triple(Notifier.CH_LO, NotificationManager.IMPORTANCE_DEFAULT, tr("Unduhan selesai/gagal", "Download done/failed"))
            )) {
                val ch = NotificationChannel(id, name, imp)
                ch.setSound(null, null)
                ch.enableVibration(false)
                nm.createNotificationChannel(ch)
            }
        }
    }
}

object Prefs {
    private fun sp(c: Context) = c.getSharedPreferences("kypcm", Context.MODE_PRIVATE)

    fun bool(c: Context, k: String, def: Boolean) = sp(c).getBoolean(k, def)
    fun setBool(c: Context, k: String, v: Boolean) = sp(c).edit().putBoolean(k, v).apply()
    fun str(c: Context, k: String, def: String) = sp(c).getString(k, def) ?: def
    fun setStr(c: Context, k: String, v: String) = sp(c).edit().putString(k, v).apply()
    fun long(c: Context, k: String, def: Long) = sp(c).getLong(k, def)
    fun setLong(c: Context, k: String, v: Long) = sp(c).edit().putLong(k, v).apply()

    fun lang(c: Context) = sp(c).getInt("lang", 0)
    fun setLang(c: Context, v: Int) {
        sp(c).edit().putInt("lang", v).apply()
        L.refresh(c)
    }

    fun incognito(c: Context) = bool(c, "incognito", false)
    fun adBlock(c: Context) = bool(c, "adblock", true)
    fun popupBlock(c: Context) = bool(c, "popblock", true)
    fun trackerBlock(c: Context) = bool(c, "trackblock", true)
    fun redirectBlock(c: Context) = bool(c, "redirblock", false)

    /** Average download speed in bytes/second measured by the download service. */
    fun avgSpeed(c: Context) = long(c, "avgSpeed", 0L)

    fun threads(c: Context) = sp(c).getInt("threads", 4)
    fun setThreads(c: Context, v: Int) = sp(c).edit().putInt("threads", v).apply()

    fun parallel(c: Context) = sp(c).getInt("parallel", 2)
    fun setParallel(c: Context, v: Int) = sp(c).edit().putInt("parallel", v).apply()

    fun minImagePx(c: Context) = sp(c).getInt("minImg", 200)
    fun setMinImagePx(c: Context, v: Int) = sp(c).edit().putInt("minImg", v).apply()

    fun bubble(c: Context) = sp(c).getBoolean("bubble", false)
    fun setBubble(c: Context, v: Boolean) = sp(c).edit().putBoolean("bubble", v).apply()

    fun home(c: Context) = sp(c).getString("home", "https://www.google.com") ?: "https://www.google.com"
    fun setHome(c: Context, v: String) = sp(c).edit().putString("home", v).apply()

    fun theme(c: Context) = sp(c).getInt("theme", 0)
    fun setTheme(c: Context, v: Int) {
        sp(c).edit().putInt("theme", v).apply()
        applyTheme(c)
    }

    fun applyTheme(c: Context) {
        AppCompatDelegate.setDefaultNightMode(
            when (theme(c)) {
                1 -> AppCompatDelegate.MODE_NIGHT_NO
                2 -> AppCompatDelegate.MODE_NIGHT_YES
                else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            }
        )
    }
}

enum class MediaKind(private val id: String, private val en: String, val folder: String) {
    VIDEO("Video", "Video", "Video"),
    HLS("Video HLS", "HLS video", "Video"),
    DASH("Video DASH", "DASH video", "Video"),
    AUDIO("Audio", "Audio", "Audio"),
    IMAGE("Gambar", "Image", "Gambar"),
    FILE("File", "File", "File");

    val label: String get() = tr(id, en)
}

data class HlsVariant(val url: String, val bandwidth: Long, val resolution: String) {
    fun label(): String =
        if (resolution.contains('x')) resolution.substringAfter('x') + "p" else "${bandwidth / 1000} kbps"
}

class MediaItem(val url: String, var kind: MediaKind, val referer: String, val pageTitle: String) {
    @Volatile var width = 0
    @Volatile var height = 0
    @Volatile var size = -1L
    @Volatile var info = ""
    @Volatile var duration = 0.0
    @Volatile var checked = false
    @Volatile var variants: List<HlsVariant> = emptyList()
    @Volatile var chosen: HlsVariant? = null
}

/** Media captured on the current page. Shared by the browser and the floating bubble. */
object CaptureStore {
    private val items = LinkedHashMap<String, MediaItem>()
    private val suppressed = HashSet<String>()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())

    fun add(item: MediaItem): Boolean {
        synchronized(items) {
            if (items.containsKey(item.url) || suppressed.contains(item.url)) return false
            items[item.url] = item
        }
        changed()
        return true
    }

    fun get(url: String): MediaItem? = synchronized(items) { items[url] }

    fun remove(url: String) {
        synchronized(items) { items.remove(url) }
        changed()
    }

    fun suppress(urls: Collection<String>) {
        synchronized(items) {
            suppressed.addAll(urls)
            urls.forEach { items.remove(it) }
        }
        changed()
    }

    fun clear() {
        synchronized(items) {
            items.clear()
            suppressed.clear()
        }
        changed()
    }

    fun snapshot(): List<MediaItem> = synchronized(items) { items.values.toList() }
    fun size(): Int = synchronized(items) { items.size }

    fun changed() {
        main.post { listeners.forEach { it() } }
    }

    fun addListener(l: () -> Unit) = listeners.add(l)
    fun removeListener(l: () -> Unit) = listeners.remove(l)
}

object MediaDetector {
    private val dropParams = setOf("bytestart", "byteend", "range")
    private val segmentName = Regex("""(seg(ment)?|chunk|frag(ment)?|part)[-_]?\d+\.(mp4|m4v)$""")

    fun classify(url: String): MediaKind? {
        val u = try { Uri.parse(url) } catch (e: Exception) { return null }
        val scheme = u.scheme ?: return null
        if (scheme != "http" && scheme != "https") return null
        val host = u.host ?: ""
        if (host.contains("googlevideo.com")) return null
        val path = (u.path ?: "").lowercase(Locale.US)
        val last = path.substringAfterLast('/')
        val ext = if (last.contains('.')) last.substringAfterLast('.') else ""
        return when (ext) {
            "m3u8" -> MediaKind.HLS
            "mpd" -> MediaKind.DASH
            "mp4", "m4v", "webm", "mov", "mkv", "3gp", "flv" ->
                if (segmentName.containsMatchIn(last)) null else MediaKind.VIDEO
            "mp3", "m4a", "aac", "ogg", "opus", "wav", "flac" -> MediaKind.AUDIO
            "jpg", "jpeg", "png", "webp", "gif", "bmp", "avif" -> MediaKind.IMAGE
            "ts", "m4s", "key", "js", "css", "html", "json", "woff", "woff2", "svg" -> null
            else -> {
                val q = (u.encodedQuery ?: "").lowercase(Locale.US)
                when {
                    q.contains("mime=video") || q.contains("type=video") -> MediaKind.VIDEO
                    q.contains(".m3u8") || q.contains("format=m3u8") -> MediaKind.HLS
                    else -> null
                }
            }
        }
    }

    /** Drops byte-range query parameters so chunked requests of the same video become one item. */
    fun normalize(url: String): String {
        val u = try { Uri.parse(url) } catch (e: Exception) { return url }
        val names = try { u.queryParameterNames } catch (e: Exception) { return url }
        if (names.none { it.lowercase(Locale.US) in dropParams }) return url
        val b = u.buildUpon().clearQuery()
        for (n in names) {
            if (n.lowercase(Locale.US) in dropParams) continue
            for (v in u.getQueryParameters(n)) b.appendQueryParameter(n, v)
        }
        return b.build().toString()
    }
}

object Net {
    @Volatile var userAgent = ""

    data class Probe(val total: Long, val ranges: Boolean, val type: String?)

    fun open(url: String, referer: String?, range: String? = null): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.instanceFollowRedirects = true
        c.connectTimeout = 15000
        c.readTimeout = 30000
        if (userAgent.isNotEmpty()) c.setRequestProperty("User-Agent", userAgent)
        if (!referer.isNullOrEmpty()) c.setRequestProperty("Referer", referer)
        try {
            CookieManager.getInstance().getCookie(url)?.let { c.setRequestProperty("Cookie", it) }
        } catch (_: Exception) {
        }
        if (range != null) c.setRequestProperty("Range", range)
        return c
    }

    fun probe(url: String, referer: String?): Probe {
        val c = open(url, referer, "bytes=0-0")
        try {
            val code = c.responseCode
            if (code >= 400) throw IOException("HTTP $code")
            val type = c.contentType
            if (code == 206) {
                val cr = c.getHeaderField("Content-Range") ?: ""
                val total = cr.substringAfter('/', "").trim().toLongOrNull() ?: -1L
                return Probe(total, true, type)
            }
            return Probe(c.contentLengthLong, false, type)
        } finally {
            c.disconnect()
        }
    }

    fun readBytes(url: String, referer: String?): ByteArray {
        val c = open(url, referer)
        try {
            val code = c.responseCode
            if (code >= 400) throw IOException("HTTP $code")
            return c.inputStream.use { it.readBytes() }
        } finally {
            c.disconnect()
        }
    }

    fun readText(url: String, referer: String?): String = String(readBytes(url, referer), Charsets.UTF_8)
}

object Util {
    private val generic = setOf("index", "master", "playlist", "video", "manifest", "main", "media", "stream", "default")

    fun humanSize(b: Long): String = when {
        b < 0 -> "?"
        b < 1024 -> "$b B"
        b < 1024 * 1024 -> String.format(Locale.US, "%.0f KB", b / 1024.0)
        b < 1024L * 1024 * 1024 -> String.format(Locale.US, "%.1f MB", b / 1048576.0)
        else -> String.format(Locale.US, "%.2f GB", b / 1073741824.0)
    }

    fun duration(secs: Double): String {
        val s = secs.toLong()
        return if (s >= 3600) String.format(Locale.US, "%d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60)
        else String.format(Locale.US, "%d:%02d", s / 60, s % 60)
    }

    /** Rough download time for [bytes] at the measured average speed. */
    fun eta(c: Context, bytes: Long): String {
        if (bytes <= 0) return ""
        val speed = Prefs.avgSpeed(c).takeIf { it > 0 } ?: 1_500_000L
        val s = (bytes / speed).coerceAtLeast(1)
        return "~" + when {
            s < 60 -> tr("$s dtk", "$s s")
            s < 3600 -> tr("${s / 60} mnt", "${s / 60} min")
            else -> tr("${s / 3600} jam", "${s / 3600} h")
        }
    }

    fun sanitize(s: String): String =
        s.replace(Regex("""[\\/:*?"<>|\n\r\t]"""), "_").trim().take(80).ifEmpty { "media" }

    fun extOf(url: String): String {
        val seg = try { Uri.parse(url).lastPathSegment } catch (e: Exception) { null } ?: return ""
        val i = seg.lastIndexOf('.')
        return if (i >= 0 && seg.length - i in 2..6) seg.substring(i + 1).lowercase(Locale.US) else ""
    }

    fun fileName(url: String, kind: MediaKind, title: String): String {
        val seg = try { Uri.parse(url).lastPathSegment } catch (e: Exception) { null } ?: ""
        var base = if (seg.contains('.')) seg.substringBeforeLast('.') else seg
        if (kind == MediaKind.HLS || kind == MediaKind.DASH || base.length < 3 ||
            base.lowercase(Locale.US) in generic || base.length > 60
        ) {
            base = title.ifBlank { if (kind == MediaKind.IMAGE) "gambar" else "video" }
        }
        val ext = when (kind) {
            MediaKind.HLS, MediaKind.DASH -> "mp4"
            else -> extOf(url).ifEmpty {
                when (kind) {
                    MediaKind.IMAGE -> "jpg"
                    MediaKind.AUDIO -> "m4a"
                    MediaKind.FILE -> "bin"
                    else -> "mp4"
                }
            }
        }
        return sanitize(base) + "." + ext
    }

    fun mime(name: String): String =
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.').lowercase(Locale.US))
            ?: "application/octet-stream"
}

/** Small thumbnail loader for captured images. */
object Thumbs {
    private val cache = object : LruCache<String, Bitmap>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val pool = Executors.newFixedThreadPool(3)
    private val main = Handler(Looper.getMainLooper())

    fun load(iv: ImageView, url: String, referer: String) {
        iv.tag = url
        val hit = cache.get(url)
        if (hit != null) {
            iv.setImageBitmap(hit)
            return
        }
        iv.setImageDrawable(null)
        pool.execute {
            val bmp = try {
                val bytes = Net.readBytes(url, referer)
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
                var s = 1
                while (o.outWidth / (s * 2) >= 96 && o.outHeight / (s * 2) >= 96) s *= 2
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = s })
            } catch (e: Exception) {
                null
            }
            if (bmp != null) {
                cache.put(url, bmp)
                main.post { if (iv.tag == url) iv.setImageBitmap(bmp) }
            }
        }
    }
}
