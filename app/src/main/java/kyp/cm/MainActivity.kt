package kyp.cm

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.provider.Settings
import android.text.InputType
import android.util.Patterns
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.OvershootInterpolator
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
import android.widget.AutoCompleteTextView
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.ImageButton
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
import java.io.ByteArrayInputStream
import java.net.URLEncoder
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var web: WebView
    private lateinit var urlBar: AutoCompleteTextView
    private lateinit var progress: ProgressBar
    private lateinit var fab: ExtendedFloatingActionButton
    private lateinit var frame: FrameLayout
    private lateinit var incogBtn: ImageButton
    private var incogBlink: ObjectAnimator? = null

    @Volatile private var currentPage = ""
    @Volatile private var currentTitle = ""
    @Volatile private var incognito = false
    @Volatile private var adBlock = true
    @Volatile private var trackerBlock = true

    private val probePool = Executors.newFixedThreadPool(3)
    private val handler = Handler(Looper.getMainLooper())
    private var customView: View? = null
    private var customCallback: WebChromeClient.CustomViewCallback? = null
    private var sheetRefresh: (() -> Unit)? = null
    private var lastCount = 0
    private var lastCaptureAnim = 0L
    private var langStamp = 0
    private var historyStamp = 0

    private val storeListener: () -> Unit = {
        onCaptureChanged()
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
        langStamp = L.stamp
        AdBlock.load(this)
        historyStamp = HistoryRepo.clearStamp
        buildUi()
        setupWeb()
        applyPrivacy()
        CaptureStore.addListener(storeListener)
        lastCount = CaptureStore.size()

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

        if (savedInstanceState == null && !splashShown) {
            splashShown = true
            val splash = SplashView(this) {}
            (window.decorView as FrameLayout).addView(
                splash, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            )
            splash.start()
        }

        if (!handleIntent(intent)) web.loadUrl(Prefs.home(this))
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        if (langStamp != L.stamp) {
            recreate()
            return
        }
        if (historyStamp != HistoryRepo.clearStamp) {
            historyStamp = HistoryRepo.clearStamp
            web.clearHistory()
            web.clearFormData()
        }
        applyPrivacy()
        web.onResume()
        handler.postDelayed(scanTick, 2000)
        onCaptureChanged()
    }

    override fun onPause() {
        handler.removeCallbacks(scanTick)
        AdBlock.save(this)
        web.onPause()
        CookieManager.getInstance().flush()
        super.onPause()
    }

    override fun onDestroy() {
        CaptureStore.removeListener(storeListener)
        probePool.shutdownNow()
        incogBlink?.cancel()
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
            setPadding(dp(4), dp(6), dp(2), dp(6))
        }
        incogBtn = iconButton(R.drawable.ic_incognito, tr("Incognito", "Incognito")) { toggleIncognito() }
        urlBar = AutoCompleteTextView(this).apply {
            hint = tr("Cari atau ketik alamat web", "Search or type a web address")
            setSingleLine()
            textSize = 14f
            imeOptions = EditorInfo.IME_ACTION_GO
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            background = rounded(surfaceVar, 22)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            setSelectAllOnFocus(true)
            threshold = 1
            setAdapter(SuggestAdapter(this@MainActivity))
            setOnItemClickListener { parent, _, position, _ ->
                go(parent.getItemAtPosition(position) as String)
            }
            setOnEditorActionListener { _, _, _ ->
                go(text.toString())
                true
            }
        }
        top.addView(incogBtn)
        top.addView(urlBar, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        top.addView(iconButton(R.drawable.ic_refresh, tr("Muat ulang", "Reload")) { web.reload() })

        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
        }

        frame = FrameLayout(this)
        web = WebView(this)
        frame.addView(web, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        fab = ExtendedFloatingActionButton(this).apply {
            text = ""
            setIconResource(R.drawable.ic_magnet)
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
        bottom.addView(iconButton(R.drawable.ic_back, tr("Kembali", "Back")) { if (web.canGoBack()) web.goBack() }, lp())
        bottom.addView(iconButton(R.drawable.ic_forward, tr("Maju", "Forward")) { if (web.canGoForward()) web.goForward() }, lp())
        bottom.addView(iconButton(R.drawable.ic_home, tr("Beranda", "Home")) { web.loadUrl(Prefs.home(this)) }, lp())
        bottom.addView(iconButton(R.drawable.ic_history, tr("Riwayat", "History")) {
            startActivity(Intent(this, HistoryActivity::class.java))
        }, lp())
        bottom.addView(iconButton(R.drawable.ic_download, tr("Unduhan", "Downloads")) {
            startActivity(Intent(this, DownloadsActivity::class.java))
        }, lp())
        bottom.addView(iconButton(R.drawable.ic_more, tr("Pengaturan", "Settings")) {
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
        urlBar.dismissDropDown()
        web.loadUrl(url)
        web.requestFocus()
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(urlBar.windowToken, 0)
    }

    // ---------------- Incognito ----------------

    private fun toggleIncognito() {
        val on = !Prefs.incognito(this)
        Prefs.setBool(this, "incognito", on)
        if (!on) {
            web.clearCache(true)
            web.clearFormData()
        }
        applyPrivacy()
        toast(
            if (on) tr("Incognito aktif: riwayat, cookie & cache tidak disimpan", "Incognito on: history, cookies & cache are not saved")
            else tr("Incognito nonaktif", "Incognito off")
        )
    }

    private fun applyPrivacy() {
        incognito = Prefs.incognito(this)
        adBlock = Prefs.adBlock(this)
        trackerBlock = Prefs.trackerBlock(this)
        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(!incognito)
        cm.setAcceptThirdPartyCookies(web, !incognito)
        web.settings.cacheMode = if (incognito) WebSettings.LOAD_NO_CACHE else WebSettings.LOAD_DEFAULT
        web.settings.javaScriptCanOpenWindowsAutomatically = !Prefs.popupBlock(this)

        val accent = themeColor(androidx.appcompat.R.attr.colorPrimary, Color.YELLOW)
        incogBlink?.cancel()
        if (incognito) {
            incogBtn.setColorFilter(accent)
            incogBlink = ObjectAnimator.ofFloat(incogBtn, "alpha", 1f, 0.2f).apply {
                duration = 650
                repeatCount = ValueAnimator.INFINITE
                repeatMode = ValueAnimator.REVERSE
                start()
            }
            urlBar.background = rounded(0xFF3A3220.toInt(), 22)
            urlBar.setTextColor(Color.WHITE)
            urlBar.setHintTextColor(0xFFBFB08A.toInt())
        } else {
            incogBtn.clearColorFilter()
            incogBtn.alpha = 1f
            urlBar.background = rounded(themeColor(com.google.android.material.R.attr.colorSurfaceVariant, Color.LTGRAY), 22)
            urlBar.setTextColor(themeColor(com.google.android.material.R.attr.colorOnSurface, Color.BLACK))
            urlBar.setHintTextColor(0x88888888.toInt())
        }
    }

    // ---------------- Capture feedback ----------------

    private fun onCaptureChanged() {
        val all = CaptureStore.snapshot()
        val n = all.size
        if (n == 0) {
            fab.visibility = View.GONE
            lastCount = 0
            return
        }
        val videos = all.count { it.kind != MediaKind.IMAGE }
        val images = n - videos
        fab.text = listOfNotNull(
            if (videos > 0) "$videos video" else null,
            if (images > 0) tr("$images gambar", "$images image" + if (images > 1) "s" else "") else null
        ).joinToString(" • ")
        val wasHidden = fab.visibility != View.VISIBLE
        fab.visibility = View.VISIBLE
        if (n > lastCount && Prefs.bool(this, "animCapture", true)) {
            val newest = all.last()
            captureAnimation(wasHidden, newest.kind != MediaKind.IMAGE, n - lastCount)
        }
        lastCount = n
    }

    private fun captureAnimation(firstShow: Boolean, video: Boolean, added: Int) {
        val now = System.currentTimeMillis()
        if (!firstShow && now - lastCaptureAnim < 500) return
        lastCaptureAnim = now
        if (firstShow) {
            fab.scaleX = 0f; fab.scaleY = 0f
            fab.animate().scaleX(1f).scaleY(1f).setInterpolator(OvershootInterpolator(2.5f)).setDuration(380).start()
        } else {
            fab.animate().scaleX(1.18f).scaleY(1.18f).rotation(-6f).setDuration(110).withEndAction {
                fab.animate().scaleX(1f).scaleY(1f).rotation(0f)
                    .setInterpolator(OvershootInterpolator(3f)).setDuration(300).start()
            }.start()
        }
        // floating "+1" chip that rises from the button and fades out
        val accent = themeColor(androidx.appcompat.R.attr.colorPrimary, Color.YELLOW)
        val chip = TextView(this).apply {
            text = "+$added " + if (video) "video" else tr("gambar", "image")
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(0xFF212121.toInt())
            background = rounded(accent, 12)
            setPadding(dp(10), dp(4), dp(10), dp(4))
        }
        frame.addView(chip, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END
        ).apply { setMargins(0, 0, dp(28), dp(80)) })
        chip.scaleX = 0.6f; chip.scaleY = 0.6f
        chip.animate().scaleX(1f).scaleY(1f).translationY(-dp(70).toFloat()).alpha(0f)
            .setStartDelay(150).setDuration(900).withEndAction { frame.removeView(chip) }.start()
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

    private fun hostOf(u: String): String = try { Uri.parse(u).host ?: "" } catch (e: Exception) { "" }

    private fun countBlocked() {
        AdBlock.blocked.incrementAndGet()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWeb() {
        with(web.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            loadWithOverviewMode = true
            useWideViewPort = true
            builtInZoomControls = true
            displayZoomControls = false
            setSupportMultipleWindows(true)
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        }
        Net.userAgent = web.settings.userAgentString
        web.addJavascriptInterface(Bridge(), "KypCM")

        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val host = request.url.host ?: ""
                if (!request.isForMainFrame && host.isNotEmpty() &&
                    ((adBlock && AdBlock.isAd(host)) || (trackerBlock && AdBlock.isTracker(host)))
                ) {
                    countBlocked()
                    return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                }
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
                if (scheme != "http" && scheme != "https") return true
                if (request.isForMainFrame && !request.hasGesture() && !request.isRedirect &&
                    Prefs.redirectBlock(this@MainActivity) && currentPage.isNotEmpty()
                ) {
                    val from = hostOf(currentPage).removePrefix("www.")
                    val to = (request.url.host ?: "").removePrefix("www.")
                    if (from.isNotEmpty() && to.isNotEmpty() && !to.endsWith(from) && !from.endsWith(to)) {
                        countBlocked()
                        toast(tr("Pengalihan paksa diblokir", "Forced redirect blocked"))
                        return true
                    }
                }
                return false
            }

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                if (url != currentPage) CaptureStore.clear()
                currentPage = url
                if (!urlBar.hasFocus()) urlBar.setText(url, false)
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (adBlock) view.evaluateJavascript(AdBlock.COSMETIC_JS, null)
                scan()
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                currentPage = url
                if (!urlBar.hasFocus()) urlBar.setText(url, false)
                if (!incognito && !isReload) HistoryRepo.add(url, view.title ?: "")
            }
        }

        web.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                progress.progress = newProgress
                progress.visibility = if (newProgress < 100) View.VISIBLE else View.GONE
            }

            override fun onReceivedTitle(view: WebView, title: String?) {
                currentTitle = title ?: ""
                if (!incognito) HistoryRepo.updateTitle(view.url ?: currentPage, currentTitle)
            }

            override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
                if (Prefs.popupBlock(this@MainActivity) && !isUserGesture) {
                    countBlocked()
                    toast(tr("Pop-up diblokir", "Pop-up blocked"))
                    return false
                }
                // open the new window in the same tab
                val temp = WebView(this@MainActivity)
                temp.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                        val target = r.url.toString()
                        val host = r.url.host ?: ""
                        if (Prefs.popupBlock(this@MainActivity) && AdBlock.isAd(host)) {
                            countBlocked()
                            toast(tr("Pop-up iklan diblokir", "Ad pop-up blocked"))
                        } else if (target.startsWith("http")) {
                            web.loadUrl(target)
                        }
                        v.destroy()
                        return true
                    }
                }
                val transport = resultMsg.obj as WebView.WebViewTransport
                transport.webView = temp
                resultMsg.sendToTarget()
                return true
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
                .setTitle(tr("Unduh file?", "Download file?"))
                .setMessage("$name\n${Util.humanSize(length)}")
                .setPositiveButton(tr("Unduh", "Download")) { _, _ ->
                    DownloadService.enqueue(this, listOf(DownloadService.Req(url, currentPage, kind, name)))
                    toast(tr("Ditambahkan ke unduhan", "Added to downloads"))
                }
                .setNegativeButton(tr("Batal", "Cancel"), null)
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
              function add(t,u,w,h,d){u=abs(u);if(u&&u.indexOf('blob:')!==0&&u.indexOf('data:')!==0)out.push({t:t,u:u,w:w||0,h:h||0,d:d||0});}
              document.querySelectorAll('video').forEach(function(v){
                var d=isFinite(v.duration)?v.duration:0;
                add('v',v.currentSrc||v.src,v.videoWidth,v.videoHeight,d);
                v.querySelectorAll('source').forEach(function(s){add('v',s.src,0,0,d);});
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
                    addMedia(u, kind, currentPage, o.optInt("w"), o.optInt("h"), o.optDouble("d", 0.0))
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun addMedia(rawUrl: String, kind: MediaKind, referer: String, w: Int, h: Int, dur: Double = 0.0) {
        val url = MediaDetector.normalize(rawUrl)
        val item = MediaItem(url, kind, referer, currentTitle).apply {
            width = w
            height = h
            if (dur > 0) duration = dur
        }
        if (CaptureStore.add(item)) {
            if (kind != MediaKind.IMAGE) probePool.execute { probe(item) }
        } else {
            CaptureStore.get(url)?.let {
                var changed = false
                if (w > 0 && it.width == 0) { it.width = w; it.height = h; changed = true }
                if (dur > 0 && it.duration <= 0) { it.duration = dur; changed = true }
                if (changed) CaptureStore.changed()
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
                        item.info = tr("${v.size} kualitas", "${v.size} qualities")
                        v.firstOrNull()?.let { best ->
                            try {
                                val sub = Net.readText(best.url, item.referer)
                                item.duration = Regex("""#EXTINF:([\d.]+)""").findAll(sub)
                                    .sumOf { it.groupValues[1].toDoubleOrNull() ?: 0.0 }
                                estimateHlsSize(item, best.bandwidth)
                            } catch (_: Exception) {
                            }
                        }
                        CaptureStore.suppress(v.map { it.url })
                    } else {
                        item.duration = Regex("""#EXTINF:([\d.]+)""").findAll(text)
                            .sumOf { it.groupValues[1].toDoubleOrNull() ?: 0.0 }
                        val pl = Hls.media(item.url, text)
                        pl.unsupported?.let { item.info = it }
                    }
                }
                MediaKind.DASH -> item.info = tr("DASH (belum didukung)", "DASH (not supported yet)")
                else -> {
                    val p = Net.probe(item.url, item.referer)
                    if (p.type?.startsWith("text/") == true || (p.total in 0L..150_000L && item.kind == MediaKind.VIDEO)) {
                        CaptureStore.remove(item.url)
                        return
                    }
                    item.size = p.total
                    CaptureStore.changed()
                    if (item.duration <= 0 && Prefs.bool(this, "showDur", true)) readDuration(item)
                }
            }
        } catch (e: Exception) {
            item.info = tr("Belum bisa dicek", "Could not check")
        }
        CaptureStore.changed()
    }

    private fun estimateHlsSize(item: MediaItem, bandwidth: Long) {
        if (bandwidth > 0 && item.duration > 0) item.size = (bandwidth / 8.0 * item.duration).toLong()
    }

    private fun readDuration(item: MediaItem) {
        val r = MediaMetadataRetriever()
        try {
            val headers = HashMap<String, String>()
            if (Net.userAgent.isNotEmpty()) headers["User-Agent"] = Net.userAgent
            if (item.referer.isNotEmpty()) headers["Referer"] = item.referer
            r.setDataSource(item.url, headers)
            val ms = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            if (ms > 0) item.duration = ms / 1000.0
            if (item.width == 0) {
                item.width = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                item.height = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            }
        } catch (_: Exception) {
        } finally {
            try { r.release() } catch (_: Exception) { }
        }
    }

    // ---------------- Media sheet ----------------

    private class Row(
        val check: CheckBox, val thumb: ImageView, val title: TextView,
        val sub: TextView, val quality: TextView
    )

    private fun describe(item: MediaItem): String {
        val parts = ArrayList<String>()
        if (Prefs.bool(this, "showType", true)) parts += item.kind.label
        if (Prefs.bool(this, "showRes", true) && item.width > 0) parts += "${item.width}×${item.height}"
        if (Prefs.bool(this, "showDur", true) && item.duration > 0) parts += Util.duration(item.duration)
        if (Prefs.bool(this, "showSize", true) && item.size > 0) parts += Util.humanSize(item.size)
        if (Prefs.bool(this, "showEta", true) && item.size > 0) parts += Util.eta(this, item.size)
        if (Prefs.bool(this, "showSource", false)) hostOf(item.referer.ifEmpty { item.url }).removePrefix("www.").takeIf { it.isNotEmpty() }?.let { parts += it }
        if (item.info.isNotEmpty()) parts += item.info
        return parts.joinToString(" • ")
    }

    private fun showSheet() {
        val dlg = BottomSheetDialog(this)
        var filter = 0
        val showThumb = Prefs.bool(this, "showThumb", true)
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
        val labels = listOf(tr("Semua", "All"), "Video", tr("Gambar", "Images"))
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
            text = tr(
                "Belum ada media. Putar videonya dulu atau gulir halaman supaya gambar termuat.",
                "No media yet. Play the video or scroll the page so images load."
            )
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
                r.sub.text = describe(item)
                r.thumb.visibility = if (showThumb) View.VISIBLE else View.GONE
                if (showThumb && item.kind == MediaKind.IMAGE) {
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
                            .setTitle(tr("Pilih kualitas", "Choose quality"))
                            .setItems(item.variants.map { it.label() }.toTypedArray()) { _, which ->
                                item.chosen = item.variants[which]
                                estimateHlsSize(item, item.variants[which].bandwidth)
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
        val selectAll = MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle)
        val clear = MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle).apply {
            text = tr("Bersihkan", "Clear")
        }
        val download = MaterialButton(this)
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
            title.text = tr("Media tertangkap (${all.size})", "Captured media (${all.size})")
            empty.visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
            val n = all.count { it.checked }
            download.text = if (n > 0) tr("Unduh ($n)", "Download ($n)") else tr("Unduh", "Download")
            download.isEnabled = n > 0
            selectAll.text = if (shown.isNotEmpty() && shown.all { it.checked }) tr("Batal pilih", "Deselect") else tr("Pilih semua", "Select all")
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
        clear.setOnClickListener { CaptureStore.clear() }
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
            toast(tr("${reqs.size} unduhan ditambahkan", "${reqs.size} download(s) added"))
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
            setTextColor(themeColor(com.google.android.material.R.attr.colorTertiary, Color.DKGRAY))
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
        private var splashShown = false

        fun extractUrl(text: String): String? {
            val m = Patterns.WEB_URL.matcher(text)
            if (!m.find()) return null
            val u = m.group()
            return if (u.startsWith("http://") || u.startsWith("https://")) u else "https://$u"
        }
    }
}
