package kyp.cm

import android.animation.ValueAnimator
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.net.Uri
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.widget.BaseAdapter
import android.widget.Filter
import android.widget.Filterable
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

// ---------------- Language ----------------

object L {
    @Volatile var en = false
    @Volatile var stamp = 0

    fun refresh(c: Context) {
        en = when (Prefs.lang(c)) {
            1 -> false
            2 -> true
            else -> Locale.getDefault().language.let { it != "in" && it != "id" }
        }
        stamp++
    }
}

/** Returns the Indonesian or English text depending on the chosen language. */
fun tr(id: String, en: String): String = if (L.en) en else id

// ---------------- Notifications (custom sound / vibration) ----------------

object Notifier {
    const val CH_HI = "event_hi"
    const val CH_LO = "event_lo"

    fun soundTitle(c: Context, value: String): String = when (value) {
        "" -> tr("Senyap", "Silent")
        "default" -> tr("Bawaan sistem", "System default")
        else -> try {
            RingtoneManager.getRingtone(c, Uri.parse(value))?.getTitle(c) ?: value
        } catch (e: Exception) {
            value
        }
    }

    /** done = true for "download finished", false for "download failed". */
    fun event(c: Context, done: Boolean, id: Int, title: String, text: String, pi: PendingIntent?) {
        val enabled = if (done) Prefs.bool(c, "nDone", true) else Prefs.bool(c, "nFail", true)
        if (!enabled) return
        val ch = if (Prefs.bool(c, "nHeads", true)) CH_HI else CH_LO
        val b = NotificationCompat.Builder(c, ch)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .setColor(0xFFFFB300.toInt())
            .setPriority(NotificationCompat.PRIORITY_HIGH)
        if (pi != null) b.setContentIntent(pi)
        try {
            c.getSystemService(NotificationManager::class.java).notify(id, b.build())
        } catch (_: Exception) {
        }
        playSound(c, Prefs.str(c, if (done) "sDone" else "sFail", "default"))
        if (Prefs.bool(c, if (done) "vDone" else "vFail", true)) vibrate(c, done)
    }

    fun playSound(c: Context, value: String) {
        if (value.isEmpty()) return
        try {
            val uri = if (value == "default") Settings.System.DEFAULT_NOTIFICATION_URI else Uri.parse(value)
            val r = RingtoneManager.getRingtone(c, uri) ?: return
            r.audioAttributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            r.play()
        } catch (_: Exception) {
        }
    }

    fun vibrate(c: Context, done: Boolean) {
        try {
            val v = c.getSystemService(Vibrator::class.java) ?: return
            val pattern = if (done) longArrayOf(0, 120, 80, 120) else longArrayOf(0, 400, 120, 400)
            v.vibrate(VibrationEffect.createWaveform(pattern, -1))
        } catch (_: Exception) {
        }
    }
}

// ---------------- Browsing history ----------------

class HEntry(val url: String, @Volatile var title: String, val time: Long)

object HistoryRepo {
    private val items = ArrayList<HEntry>()
    private var file: File? = null
    @Volatile var clearStamp = 0

    fun load(c: Context) {
        val f = File(c.filesDir, "history.json")
        file = f
        if (!f.exists()) return
        try {
            val arr = JSONArray(f.readText())
            synchronized(items) {
                items.clear()
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    items.add(HEntry(o.getString("u"), o.optString("t"), o.getLong("w")))
                }
            }
        } catch (_: Exception) {
        }
    }

    fun add(url: String, title: String) {
        if (!url.startsWith("http")) return
        synchronized(items) {
            val first = items.firstOrNull()
            if (first != null && first.url == url) {
                if (title.isNotEmpty()) first.title = title
            } else {
                items.add(0, HEntry(url, title, System.currentTimeMillis()))
                while (items.size > 3000) items.removeAt(items.size - 1)
            }
        }
        save()
    }

    fun updateTitle(url: String, title: String) {
        if (title.isEmpty()) return
        synchronized(items) { items.firstOrNull { it.url == url }?.title = title }
        save()
    }

    fun all(): List<HEntry> = synchronized(items) { items.toList() }

    fun search(q: String, limit: Int = 500): List<HEntry> {
        val k = q.trim().lowercase(Locale.ROOT)
        return synchronized(items) {
            val seen = HashSet<String>()
            items.asSequence()
                .filter { k.isEmpty() || it.url.lowercase(Locale.ROOT).contains(k) || it.title.lowercase(Locale.ROOT).contains(k) }
                .filter { seen.add(it.url) }
                .take(limit).toList()
        }
    }

    fun remove(e: HEntry) {
        synchronized(items) { items.remove(e) }
        save()
    }

    /** Removes entries newer than [ms] milliseconds ago; ms <= 0 removes everything. */
    fun clear(ms: Long) {
        val since = System.currentTimeMillis() - ms
        synchronized(items) {
            if (ms <= 0) items.clear() else items.removeAll { it.time >= since }
        }
        clearStamp++
        save()
    }

    @Synchronized
    private fun save() {
        val f = file ?: return
        val arr = JSONArray()
        synchronized(items) { items.forEach { arr.put(JSONObject().put("u", it.url).put("t", it.title).put("w", it.time)) } }
        try {
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(arr.toString())
            tmp.renameTo(f)
        } catch (_: Exception) {
        }
    }
}

/** Address-bar suggestions from history (matches anywhere in the URL or title). */
class SuggestAdapter(private val c: Context) : BaseAdapter(), Filterable {
    private var shown: List<HEntry> = emptyList()

    override fun getCount() = shown.size
    override fun getItem(position: Int): String = shown[position].url
    override fun getItemId(position: Int) = position.toLong()

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val row = (convertView as? LinearLayout) ?: LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(c.dp(16), c.dp(8), c.dp(16), c.dp(8))
            addView(TextView(c).apply { textSize = 14f; maxLines = 1 })
            addView(TextView(c).apply { textSize = 12f; maxLines = 1; alpha = 0.65f })
        }
        val e = shown[position]
        (row.getChildAt(0) as TextView).text = e.title.ifEmpty { e.url }
        (row.getChildAt(1) as TextView).text = e.url
        return row
    }

    override fun getFilter(): Filter = object : Filter() {
        override fun performFiltering(constraint: CharSequence?): FilterResults {
            val q = constraint?.toString() ?: ""
            val list = if (q.isBlank()) emptyList() else HistoryRepo.search(q, 8)
            return FilterResults().apply { values = list; count = list.size }
        }

        @Suppress("UNCHECKED_CAST")
        override fun publishResults(constraint: CharSequence?, results: FilterResults?) {
            shown = (results?.values as? List<HEntry>) ?: emptyList()
            notifyDataSetChanged()
        }

        override fun convertResultToString(resultValue: Any?): CharSequence =
            (resultValue as? String) ?: ""
    }
}

// ---------------- Ad / pop-up / tracker blocking ----------------

object AdBlock {
    val blocked = java.util.concurrent.atomic.AtomicLong(-1)

    fun load(c: Context) {
        if (blocked.get() < 0) blocked.set(Prefs.long(c, "blocked", 0))
    }

    fun save(c: Context) {
        if (blocked.get() >= 0) Prefs.setLong(c, "blocked", blocked.get())
    }

    fun reset(c: Context) {
        blocked.set(0)
        save(c)
    }
    private val ads = setOf(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com", "adservice.google.com",
        "pagead2.googlesyndication.com", "adnxs.com", "taboola.com", "outbrain.com", "popads.net",
        "popcash.net", "propellerads.com", "propellerclick.com", "adsterra.com", "adsterratools.com",
        "exoclick.com", "exosrv.com", "juicyads.com", "trafficjunky.net", "trafficstars.com",
        "onclickads.net", "onclkds.com", "mgid.com", "revcontent.com", "criteo.com", "criteo.net",
        "pubmatic.com", "rubiconproject.com", "openx.net", "adform.net", "amazon-adsystem.com",
        "advertising.com", "zedo.com", "media.net", "bidswitch.net", "casalemedia.com",
        "smartadserver.com", "yieldmo.com", "teads.tv", "adcolony.com", "applovin.com",
        "vungle.com", "inmobi.com", "chartboost.com", "adskeeper.com", "hilltopads.net",
        "clickadu.com", "a-ads.com", "coinzilla.com", "bitmedia.io", "adcash.com", "admaven.com",
        "ad-maven.com", "popmyads.com", "richpush.co", "pushame.com", "adspyglass.com",
        "realsrv.com", "tsyndicate.com", "magsrv.com", "a.magsrv.com", "ad.plus", "adpushup.com",
        "33across.com", "sharethrough.com", "spotxchange.com", "springserve.com", "lijit.com",
        "sovrn.com", "indexww.com", "contextweb.com", "gumgum.com", "undertone.com", "zemanta.com",
        "yandexadexchange.net", "an.yandex.ru", "ads.yahoo.com", "adtech.de", "serving-sys.com",
        "adsrvr.org", "moatads.com", "2mdn.net", "imasdk.googleapis.com", "ad.doubleclick.net",
        "galaksion.com", "clickaine.com", "dolohen.com", "acint.net", "adsco.re", "popunder.net"
    )
    private val trackers = setOf(
        "google-analytics.com", "googletagmanager.com", "googletagservices.com", "scorecardresearch.com",
        "quantserve.com", "hotjar.com", "mixpanel.com", "segment.io", "segment.com", "amplitude.com",
        "newrelic.com", "nr-data.net", "chartbeat.com", "chartbeat.net", "crazyegg.com", "mouseflow.com",
        "fullstory.com", "clarity.ms", "bat.bing.com", "analytics.tiktok.com", "ads.tiktok.com",
        "mc.yandex.ru", "statcounter.com", "histats.com", "addthis.com", "omtrdc.net", "demdex.net",
        "everesttech.net", "krxd.net", "bluekai.com", "exelator.com", "rlcdn.com", "agkn.com",
        "mathtag.com", "tapad.com", "crwdcntrl.net", "adroll.com", "branch.io"
    )

    private fun matches(set: Set<String>, host: String): Boolean {
        var h = host.lowercase(Locale.ROOT)
        while (true) {
            if (set.contains(h)) return true
            val i = h.indexOf('.')
            if (i < 0 || h.indexOf('.', i + 1) < 0) return false
            h = h.substring(i + 1)
        }
    }

    fun isAd(host: String) = matches(ads, host)
    fun isTracker(host: String) = matches(trackers, host)

    const val COSMETIC_JS = """(function(){if(document.getElementById('kypcm-ab'))return;var s=document.createElement('style');s.id='kypcm-ab';s.textContent='.adsbygoogle,ins.adsbygoogle,[id^="google_ads"],[id^="div-gpt-ad"],[class*="ad-banner"],[class*="adBanner"],[class*="sponsored-ad"],iframe[src*="doubleclick"],iframe[src*="googlesyndication"],iframe[id^="aswift"],[data-ad-slot],[data-adunit]{display:none!important;}';(document.head||document.documentElement).appendChild(s);})();"""
}

// ---------------- Splash animation (option 5: media rain absorbed by the magnet) ----------------

class SplashView(c: Context, private val onDone: () -> Unit) : View(c) {
    private val tile = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFB300.toInt() }
    private val dark = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF212121.toInt() }
    private val white = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val magnet = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF212121.toInt(); style = Paint.Style.STROKE; strokeWidth = 11f
    }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 1.8f
        pathEffect = DashPathEffect(floatArrayOf(4f, 4f), 0f)
    }
    private val name = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER; isFakeBoldText = true
    }
    private val magPath = Path().apply {
        moveTo(35f, 62f); lineTo(35f, 48f)
        arcTo(RectF(35f, 33f, 65f, 63f), 180f, 180f)
        lineTo(65f, 62f)
    }
    private val tri = Path().apply { moveTo(12.5f, 51.5f); lineTo(20f, 56f); lineTo(12.5f, 60.5f); close() }
    private val rr = RectF()

    // dx, dy, delay, isRect, isWhite
    private val parts = arrayOf(
        floatArrayOf(-48f, -46f, .10f, 1f, 1f), floatArrayOf(45f, -50f, .25f, 0f, 0f),
        floatArrayOf(52f, 20f, .40f, 1f, 0f), floatArrayOf(-55f, 15f, .50f, 0f, 1f),
        floatArrayOf(0f, 30f, .60f, 1f, 1f), floatArrayOf(-30f, 32f, .75f, 0f, 0f),
        floatArrayOf(30f, -60f, .85f, 1f, 0f)
    )
    private var t = 0f
    private val total = 2.6f
    private var anim: ValueAnimator? = null

    init {
        val night = (c.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        setBackgroundColor(if (night) 0xFF1A1608.toInt() else 0xFFFFF8E1.toInt())
        name.color = if (night) 0xFFFFE7A3.toInt() else 0xFF212121.toInt()
        setOnClickListener { finish() }
    }

    fun start() {
        anim = ValueAnimator.ofFloat(0f, total).apply {
            duration = (total * 1000).toLong()
            interpolator = LinearInterpolator()
            addUpdateListener { t = it.animatedValue as Float; invalidate() }
            start()
        }
        postDelayed({ finish() }, (total * 1000).toLong())
    }

    private var finished = false
    private fun finish() {
        if (finished) return
        finished = true
        anim?.cancel()
        animate().alpha(0f).setDuration(300).withEndAction {
            (parent as? ViewGroup)?.removeView(this)
            onDone()
        }.start()
    }

    private fun prog(start: Float, dur: Float) = ((t - start) / dur).coerceIn(0f, 1f)
    private fun back(p: Float): Float { val s = 1.70158f; val x = p - 1; return 1 + (s + 1) * x * x * x + s * x * x }
    private fun outCubic(p: Float) = 1 - (1 - p).pow(3)

    override fun onDraw(canvas: Canvas) {
        val size = min(width, height) * 0.34f
        val sc = size / 100f
        canvas.save()
        canvas.translate(width / 2f - size / 2f, height / 2f - size / 2f - size * 0.15f)
        canvas.scale(sc, sc)

        tile.alpha = (255 * prog(0f, .3f)).toInt()
        canvas.drawRoundRect(0f, 0f, 100f, 100f, 22f, 22f, tile)

        // orbit ring spins in
        val rp = prog(1.5f, .8f)
        if (rp > 0f) {
            val e = outCubic(rp)
            canvas.save()
            canvas.rotate(-180f * (1 - e), 50f, 50f)
            val s = .6f + .4f * e
            canvas.scale(s, s, 50f, 50f)
            ring.alpha = (255 * e).toInt()
            canvas.drawCircle(50f, 50f, 37f, ring)
            canvas.restore()
        }

        // magnet with pulse
        val mp = prog(1.2f, .45f)
        val ms = 1f + .15f * kotlin.math.sin(Math.PI * mp).toFloat()
        canvas.save()
        canvas.scale(ms, ms, 50f, 50f)
        canvas.drawPath(magPath, magnet)
        canvas.drawRect(29.5f, 60f, 40.5f, 68f, white)
        canvas.drawRect(59.5f, 60f, 70.5f, 68f, white)
        canvas.restore()

        // media particles sucked into the poles
        for (p in parts) {
            val q = prog(p[2], .7f)
            if (q <= 0f || q >= 1f) continue
            val e = q.pow(2.2f)
            val x = p[0] * (1 - e)
            val y = p[1] * (1 - e)
            val s = 1.2f - 1.1f * e
            val a = if (q < .2f) q / .2f else 1f - e
            val paint = if (p[4] == 1f) white else dark
            paint.alpha = (255 * a).toInt().coerceIn(0, 255)
            canvas.save()
            canvas.translate(50f + x, 65f + y)
            canvas.scale(s, s)
            if (p[3] == 1f) canvas.drawRoundRect(-4f, -3f, 4f, 3f, 1f, 1f, paint) else canvas.drawCircle(0f, 0f, 3f, paint)
            canvas.restore()
            paint.alpha = 255
        }

        // final orbit items pop in
        popItem(canvas, 1.7f, 15f, 56f) {
            canvas.drawCircle(15f, 56f, 8f, white); canvas.drawPath(tri, dark)
        }
        popItem(canvas, 1.8f, 80f, 24f) {
            rr.set(73f, 18f, 87f, 30f); canvas.drawRoundRect(rr, 2f, 2f, dark)
        }
        popItem(canvas, 1.9f, 76f, 80f) { canvas.drawCircle(76f, 80f, 4f, dark) }
        canvas.restore()

        // app name
        val np = prog(1.9f, .5f)
        if (np > 0f) {
            name.textSize = size * 0.2f
            name.alpha = (255 * np).toInt()
            canvas.drawText("Kyp CM", width / 2f, height / 2f + size * 0.62f + (1 - np) * 12f, name)
            name.textSize = size * 0.11f
            name.isFakeBoldText = false
            canvas.drawText("Collect Media", width / 2f, height / 2f + size * 0.8f + (1 - np) * 12f, name)
            name.isFakeBoldText = true
        }
    }

    private inline fun popItem(canvas: Canvas, start: Float, cx: Float, cy: Float, draw: () -> Unit) {
        val p = prog(start, .45f)
        if (p <= 0f) return
        val s = max(0f, back(p))
        canvas.save()
        canvas.scale(s, s, cx, cy)
        draw()
        canvas.restore()
    }
}
