package kyp.cm

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.util.Patterns
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
import org.json.JSONArray
import java.net.URLEncoder
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var web: WebView
    private lateinit var urlBar: EditText
    private lateinit var progress: ProgressBar
    private lateinit var fab: ExtendedFloatingActionButton

    @Volatile private var currentPage = ""
    @Volatile private var currentTitle = ""

    private val probePool = Executors.newFixedThreadPool(3)
    private val handler = Handler(Looper.getMainLooper())
    private var customView: View? = null
    private var customCallback: WebChromeClient.CustomViewCallback? = null
    private var sheetRefresh: (() -> Unit)? = null
    private val storeListener: () -> Unit = {
        updateFab()
        sheetRefresh?.invoke()
    }
    private val scanTick = object : Runnable {
        override fun run() {
            scan()
            handler.postDelayed(this, 4000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        setupWeb()
        CaptureStore.addListener(storeListener)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    customView != null -> hideCustomView()
                    web.canGoBack() -> web.goBack()
                    else -> {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                        isEnabled = true
                    }
                }
            }
        })

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)

        if (Prefs.bubble(this) && Settings.canDrawOverlays(this)) FloatingService.start(this)

        if (!handleIntent(intent)) web.loadUrl(Prefs.home(this))
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        web.onResume()
        handler.postDelayed(scanTick, 2000)
        updateFab()
    }

    override fun onPause() {
        handler.removeCallbacks(scanTick)
        web.onPause()
        CookieManager.getInstance().flush()
        super.onPause()
    }

    override fun onDestroy() {
        CaptureStore.removeListener(storeListener)
        probePool.shutdownNow()
        web.destroy()
        super.onDestroy()
    }

    // ---------------- UI ----------------

    private fun buildUi() {
        val surfaceVar = themeColor(com.google.android.material.R.attr.colorSurfaceVariant, Color.LTGRAY)

        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(6), dp(2), dp(6))
        }
        urlBar = EditText(this).apply {
            hint = "Cari atau ketik alamat web"
            setSingleLine()
            textSize = 14f
            imeOptions = EditorInfo.IME_ACTION_GO
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            background = rounded(surfaceVar, 22)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            setSelectAllOnFocus(true)
            setOnEditorActionListener { _, _, _ ->
                go(text.toString())
                true
            }
        }
        top.addView(urlBar, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        top.addView(iconButton(R.drawable.ic_refresh, "Muat ulang") { web.reload() })

        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
        }

        val frame = FrameLayout(this)
        web = WebView(this)
        frame.addView(web, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        fab = ExtendedFloatingActionButton(this).apply {
            text = "0 media"
            setIconResource(R.drawable.ic_media)
            visibility = View.GONE
            setOnClickListener { showSheet() }
        }
        frame.addView(fab, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.END
        ).apply { setMargins(dp(16), dp(16), dp(16), dp(16)) })

        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val lp = { LinearLayout.LayoutParams(0, dp(52), 1f) }
        bottom.addView(iconButton(R.drawable.ic_back, "Kembali") { if (web.canGoBack()) web.goBack() }, lp())
        bottom.addView(iconButton(R.drawable.ic_forward, "Maju") { if (web.canGoForward()) web.goForward() }, lp())
        bottom.addView(iconButton(R.drawable.ic_home, "Beranda") { web.loadUrl(Prefs.home(this)) }, lp())
        bottom.addView(iconButton(R.drawable.ic_download, "Unduhan") {
            startActivity(Intent(this, DownloadsActivity::class.java))
        }, lp())
        bottom.addView(iconButton(R.drawable.ic_more, "Pengaturan") {
            startActivity(Intent(this, SettingsActivity::class.java))
        }, lp())

        column.addView(top)
        column.addView(progress, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3)))
        column.addView(frame, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        column.addView(bottom)
        setContentView(column)
    }

    private fun go(input: String) {
        val t = input.trim()
        if (t.isEmpty()) return
        val url = when {
            t.startsWith("http://") || t.startsWith("https://") -> t
            !t.contains(' ') && t.contains('.') -> "https://$t"
            else -> "https://www.google.com/search?q=" + URLEncoder.encode(t, "UTF-8")
        }
        web.loadUrl(url)
        web.requestFocus()
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(urlBar.windowToken, 0)
    }

    private fun updateFab() {
        val all = CaptureStore.snapshot()
        if (all.isEmpty()) {
            fab.visibility = View.GONE
            return
        }
        val videos = all.count { it.kind != MediaKind.IMAGE }
        val images = all.size - videos
        fab.text = listOfNotNull(
            if (videos > 0) "$videos video" else null,
            if (images > 0) "$images gambar" else null
        ).joinToString(" • ")
        fab.visibility = View.VISIBLE
    }

    private fun handleIntent(i: Intent?): Boolean {
        if (i == null) return false
        val url = i.getStringExtra("url") ?: when (i.action) {
            Intent.ACTION_VIEW -> i.dataString
            Intent.ACTION_SEND -> i.getStringExtra(Intent.EXTRA_TEXT)?.let { extractUrl(it) }
            else -> null
        }
        val openSheet = i.getBooleanExtra("openSheet", false)
        setIntent(Intent())
        if (url != null) {
            web.loadUrl(url)
            return true
        }
        if (openSheet) {
            handler.post { showSheet() }
            return currentPage.isNotEmpty()
        }
        return false
    }

    // ---------------- Browser + capture ----------------

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWeb() {
        with(web.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            loadWithOverviewMode = true
            useWideViewPort = true
            builtInZoomControls = true
            displayZoomControls = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        }
        Net.userAgent = web.settings.userAgentString
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.addJavascriptInterface(Bridge(), "KypCM")

        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val url = request.url.toString()
                val kind = MediaDetector.classify(url)
                if (kind != null && kind != MediaKind.IMAGE) {
                    val ref = request.requestHeaders["Referer"] ?: currentPage
                    addMedia(url, kind, ref, 0, 0)
                }
                return null
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val scheme = request.url.scheme ?: return true
                return scheme != "http" && scheme != "https"
            }

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                if (url != currentPage) CaptureStore.clear()
                currentPage = url
                if (!urlBar.hasFocus()) urlBar.setText(url)
            }

            override fun onPageFinished(view: WebView, url: String) {
                scan()
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                currentPage = url
                if (!urlBar.hasFocus()) urlBar.setText(url)
            }
        }

        web.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                progress.progress = newProgress
                progress.visibility = if (newProgress < 100) View.VISIBLE else View.GONE
            }

            override fun onReceivedTitle(view: WebView, title: String?) {
                currentTitle = title ?: ""
            }

            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                if (customView != null) {
                    callback.onCustomViewHidden(); return
                }
                customView = view
                customCallback = callback
                view.setBackgroundColor(Color.BLACK)
                (window.decorView as FrameLayout).addView(view, FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
                ))
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    hide(WindowInsetsCompat.Type.systemBars())
                    systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                }
            }

            override fun onHideCustomView() {
                hideCustomView()
            }
        }

        web.setDownloadListener { url, _, contentDisposition, mimeType, length ->
            val name = URLUtil.guessFileName(url, contentDisposition, mimeType)
            val kind = when {
                mimeType?.startsWith("video/") == true -> MediaKind.VIDEO
                mimeType?.startsWith("image/") == true -> MediaKind.IMAGE
                mimeType?.startsWith("audio/") == true -> MediaKind.AUDIO
                else -> MediaKind.FILE
            }
            AlertDialog.Builder(this)
                .setTitle("Unduh file?")
                .setMessage("$name\n${Util.humanSize(length)}")
                .setPositiveButton("Unduh") { _, _ ->
                    DownloadService.enqueue(this, listOf(DownloadService.Req(url, currentPage, kind, name)))
                    toast("Ditambahkan ke unduhan")
                }
                .setNegativeButton("Batal", null)
                .show()
        }
    }

    private fun hideCustomView() {
        val v = customView ?: return
        (window.decorView as FrameLayout).removeView(v)
        customCallback?.onCustomViewHidden()
        customView = null
        customCallback = null
        WindowCompat.getInsetsController(window, window.decorView).show(WindowInsetsCompat.Type.systemBars())
    }

    private fun scan() {
        val min = Prefs.minImagePx(this)
        val js = """
            (function(){try{
              var out=[],min=$min;
              function abs(u){try{return u?new URL(u,location.href).href:null}catch(e){return null}}
              function add(t,u,w,h){u=abs(u);if(u&&u.indexOf('blob:')!==0&&u.indexOf('data:')!==0)out.push({t:t,u:u,w:w||0,h:h||0});}
              document.querySelectorAll('video').forEach(function(v){
                add('v',v.currentSrc||v.src,v.videoWidth,v.videoHeight);
                v.querySelectorAll('source').forEach(function(s){add('v',s.src);});
              });
              document.querySelectorAll('img').forEach(function(i){
                if(i.naturalWidth>=min&&i.naturalHeight>=min)add('i',i.currentSrc||i.src,i.naturalWidth,i.naturalHeight);
              });
              document.querySelectorAll('meta[property="og:video"],meta[property="og:video:url"],meta[property="og:video:secure_url"]').forEach(function(m){add('v',m.content);});
              document.querySelectorAll('meta[property="og:image"]').forEach(function(m){add('i',m.content);});
              KypCM.report(JSON.stringify(out));
            }catch(e){}})();
        """.trimIndent()
        web.evaluateJavascript(js, null)
    }

    inner class Bridge {
        @JavascriptInterface
        fun report(json: String) {
            try {
                val arr = JSONArray(json)
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val u = o.optString("u")
                    if (u.isEmpty() || u == "null") continue
                    val kind = if (o.optString("t") == "i") MediaKind.IMAGE
                    else MediaDetector.classify(u)?.takeIf { it != MediaKind.IMAGE } ?: MediaKind.VIDEO
                    addMedia(u, kind, currentPage, o.optInt("w"), o.optInt("h"))
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun addMedia(rawUrl: String, kind: MediaKind, referer: String, w: Int, h: Int) {
        val url = MediaDetector.normalize(rawUrl)
        val item = MediaItem(url, kind, referer, currentTitle).apply {
            width = w
            height = h
        }
        if (CaptureStore.add(item)) {
            if (kind != MediaKind.IMAGE) probePool.execute { probe(item) }
        } else if (w > 0) {
            CaptureStore.get(url)?.let {
                if (it.width == 0) {
                    it.width = w; it.height = h; CaptureStore.changed()
                }
            }
        }
    }

    private fun probe(item: MediaItem) {
        try {
            when (item.kind) {
                MediaKind.HLS -> {
                    val text = Net.readText(item.url, item.referer)
                    if (Hls.isMaster(text)) {
                        val v = Hls.variants(item.url, text)
                        item.variants = v
                        item.chosen = v.firstOrNull()
                        item.info = "${v.size} kualitas"
                        CaptureStore.suppress(v.map { it.url })
                    } else {
                        val secs = Regex("""#EXTINF:([\d.]+)""").findAll(text)
                            .sumOf { it.groupValues[1].toDoubleOrNull() ?: 0.0 }
                        val pl = Hls.media(item.url, text)
                        item.info = pl.unsupported ?: ("Durasi " + Util.duration(secs))
                    }
                }
                MediaKind.DASH -> item.info = "DASH (belum didukung)"
                else -> {
                    val p = Net.probe(item.url, item.referer)
                    if (p.type?.startsWith("text/") == true || (p.total in 0L..150_000L && item.kind == MediaKind.VIDEO)) {
                        CaptureStore.remove(item.url)
                        return
                    }
                    item.size = p.total
                }
            }
        } catch (e: Exception) {
            item.info = "Belum bisa dicek"
        }
        CaptureStore.changed()
    }

    // ---------------- Media sheet ----------------

    private class Row(
        val check: CheckBox, val thumb: ImageView, val title: TextView,
        val sub: TextView, val quality: TextView
    )

    private fun showSheet() {
        val dlg = BottomSheetDialog(this)
        var filter = 0
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(12))
        }
        val title = TextView(this).apply {
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
        }
        box.addView(title)

        val chips = ChipGroup(this).apply {
            isSingleSelection = true
            isSelectionRequired = true
        }
        val labels = listOf("Semua", "Video", "Gambar")
        val chipIds = labels.map { label ->
            val c = Chip(this).apply {
                id = View.generateViewId()
                text = label
                isCheckable = true
            }
            chips.addView(c)
            c.id
        }
        chips.check(chipIds[0])
        box.addView(chips)

        val empty = TextView(this).apply {
            text = "Belum ada media. Putar videonya dulu atau gulir halaman supaya gambar termuat."
            setPadding(0, dp(24), 0, dp(24))
            gravity = Gravity.CENTER
        }
        box.addView(empty)

        lateinit var refresh: () -> Unit
        val listAdapter = SimpleList<MediaItem>(
            create = { parent -> createRow(parent) },
            bind = { v, item ->
                val r = v.tag as Row
                r.check.isChecked = item.checked
                r.title.text = Util.fileName(item.url, item.kind, item.pageTitle)
                r.sub.text = listOfNotNull(
                    item.kind.label,
                    if (item.width > 0) "${item.width}×${item.height}" else null,
                    if (item.size > 0) Util.humanSize(item.size) else null,
                    item.info.ifEmpty { null }
                ).joinToString(" • ")
                if (item.kind == MediaKind.IMAGE) {
                    Thumbs.load(r.thumb, item.url, item.referer)
                } else {
                    r.thumb.tag = null
                    r.thumb.setImageResource(R.drawable.ic_media)
                }
                val chosen = item.chosen
                if (item.variants.size > 1 && chosen != null) {
                    r.quality.visibility = View.VISIBLE
                    r.quality.text = "${chosen.label()} ▾"
                    r.quality.setOnClickListener {
                        AlertDialog.Builder(this)
                            .setTitle("Pilih kualitas")
                            .setItems(item.variants.map { it.label() }.toTypedArray()) { _, which ->
                                item.chosen = item.variants[which]
                                refresh()
                            }.show()
                    }
                } else {
                    r.quality.visibility = View.GONE
                }
                v.setOnClickListener {
                    item.checked = !item.checked
                    refresh()
                }
                r.check.setOnClickListener {
                    item.checked = r.check.isChecked
                    refresh()
                }
                v.setOnLongClickListener {
                    copyText(item.chosen?.url ?: item.url)
                    true
                }
            }
        )
        val list = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = listAdapter
        }
        box.addView(list, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, (resources.displayMetrics.heightPixels * 0.5).toInt()
        ))

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, 0)
        }
        val selectAll = MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle).apply {
            text = "Pilih semua"
        }
        val clear = MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle).apply {
            text = "Bersihkan"
        }
        val download = MaterialButton(this).apply { text = "Unduh" }
        actions.addView(selectAll)
        actions.addView(clear)
        actions.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        actions.addView(download)
        box.addView(actions)

        fun visible(): List<MediaItem> = CaptureStore.snapshot().filter {
            when (filter) {
                1 -> it.kind != MediaKind.IMAGE
                2 -> it.kind == MediaKind.IMAGE
                else -> true
            }
        }

        refresh = {
            val all = CaptureStore.snapshot()
            val shown = visible()
            listAdapter.items = shown
            title.text = "Media tertangkap (${all.size})"
            empty.visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
            val n = all.count { it.checked }
            download.text = if (n > 0) "Unduh ($n)" else "Unduh"
            download.isEnabled = n > 0
            selectAll.text = if (shown.isNotEmpty() && shown.all { it.checked }) "Batal pilih" else "Pilih semua"
        }

        chips.setOnCheckedStateChangeListener { _, ids ->
            filter = chipIds.indexOf(ids.firstOrNull() ?: chipIds[0]).coerceAtLeast(0)
            refresh()
        }
        selectAll.setOnClickListener {
            val shown = visible()
            val target = !shown.all { it.checked }
            shown.forEach { it.checked = target }
            refresh()
        }
        clear.setOnClickListener {
            CaptureStore.clear()
        }
        download.setOnClickListener {
            val picked = CaptureStore.snapshot().filter { it.checked }
            if (picked.isEmpty()) return@setOnClickListener
            val reqs = picked.map {
                DownloadService.Req(
                    it.chosen?.url ?: it.url, it.referer, it.kind,
                    Util.fileName(it.url, it.kind, it.pageTitle)
                )
            }
            DownloadService.enqueue(this, reqs)
            picked.forEach { it.checked = false }
            toast("${reqs.size} unduhan ditambahkan")
            dlg.dismiss()
        }

        dlg.setContentView(box)
        dlg.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dlg.behavior.skipCollapsed = true
        sheetRefresh = refresh
        dlg.setOnDismissListener { sheetRefresh = null }
        refresh()
        dlg.show()
    }

    private fun createRow(parent: ViewGroup): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, dp(6))
            layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val check = CheckBox(this)
        val thumb = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = rounded(themeColor(com.google.android.material.R.attr.colorSurfaceVariant, Color.LTGRAY), 8)
            clipToOutline = true
        }
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), 0, dp(6), 0)
        }
        val title = TextView(this).apply {
            maxLines = 2
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
        }
        val sub = TextView(this).apply {
            textSize = 12f
            alpha = 0.75f
        }
        texts.addView(title)
        texts.addView(sub)
        val quality = TextView(this).apply {
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(themeColor(androidx.appcompat.R.attr.colorPrimary, Color.BLUE))
            setPadding(dp(8), dp(8), dp(4), dp(8))
        }
        row.addView(check)
        row.addView(thumb, LinearLayout.LayoutParams(dp(48), dp(48)))
        row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(quality)
        row.tag = Row(check, thumb, title, sub, quality)
        return row
    }

    companion object {
        fun extractUrl(text: String): String? {
            val m = Patterns.WEB_URL.matcher(text)
            if (!m.find()) return null
            val u = m.group()
            return if (u.startsWith("http://") || u.startsWith("https://")) u else "https://$u"
        }
    }
}
