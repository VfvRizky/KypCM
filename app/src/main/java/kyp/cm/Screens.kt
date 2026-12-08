package kyp.cm

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.media.RingtoneManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun AppCompatActivity.screen(title: String, content: View): MaterialToolbar {
    val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    val bar = MaterialToolbar(this).apply {
        this.title = title
        setNavigationIcon(R.drawable.ic_back)
        setNavigationOnClickListener { finish() }
    }
    col.addView(bar)
    col.addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
    setContentView(col)
    return bar
}

// ======================= Downloads =======================

class DownloadsActivity : AppCompatActivity() {

    private class Row(
        val name: TextView, val status: TextView, val bar: ProgressBar,
        val primary: MaterialButton, val secondary: MaterialButton
    )

    private lateinit var listAdapter: SimpleList<DRecord>
    private lateinit var empty: TextView
    private val listener: () -> Unit = { refresh() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val frame = FrameLayout(this)
        listAdapter = SimpleList(create = { createRow() }, bind = { v, r -> bind(v, r) })
        val list = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@DownloadsActivity)
            adapter = listAdapter
            itemAnimator = null
        }
        empty = TextView(this).apply {
            text = tr("Belum ada unduhan", "No downloads yet")
            gravity = Gravity.CENTER
            alpha = 0.7f
        }
        frame.addView(list)
        frame.addView(empty)
        val bar = screen(tr("Unduhan", "Downloads"), frame)
        bar.menu.add(tr("Hapus riwayat selesai", "Clear finished")).setOnMenuItemClickListener {
            DownloadRepo.all().filter {
                it.state == DState.DONE || it.state == DState.CANCELED || it.state == DState.FAILED
            }.forEach { DownloadService.delete(this, it.id) }
            true
        }
    }

    override fun onStart() {
        super.onStart()
        DownloadRepo.addListener(listener)
        refresh()
    }

    override fun onStop() {
        DownloadRepo.removeListener(listener)
        super.onStop()
    }

    private fun refresh() {
        val all = DownloadRepo.all()
        listAdapter.items = all
        empty.visibility = if (all.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun createRow(): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(6))
            layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val name = TextView(this).apply {
            textSize = 15f
            maxLines = 2
            setTypeface(typeface, Typeface.BOLD)
        }
        val status = TextView(this).apply {
            textSize = 12f
            alpha = 0.8f
        }
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        val btns = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        val primary = MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle)
        val secondary = MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle)
        btns.addView(secondary)
        btns.addView(primary)
        box.addView(name)
        box.addView(status)
        box.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(6)).apply { topMargin = dp(6) })
        box.addView(btns)
        box.tag = Row(name, status, bar, primary, secondary)
        return box
    }

    private fun bind(v: View, r: DRecord) {
        val row = v.tag as Row
        row.name.text = r.name
        val pct = r.percent()
        val amount = if (r.segMode) tr("Segmen ${r.done}/${r.total}", "Segment ${r.done}/${r.total}")
        else if (r.total > 0) "${Util.humanSize(r.done)} / ${Util.humanSize(r.total)}"
        else Util.humanSize(r.done)
        row.status.text = when (r.state) {
            DState.QUEUED -> tr("Menunggu antrean", "Queued")
            DState.RUNNING -> if (pct >= 0) "$amount • $pct%" else amount
            DState.PAUSED -> tr("Dijeda • $amount", "Paused • $amount")
            DState.DONE -> tr("Selesai", "Done") + " • ${Util.humanSize(r.total)} • Download/KypCM/${r.kind.folder}"
            DState.FAILED -> tr("Gagal: ", "Failed: ") + r.error
            DState.CANCELED -> tr("Dibatalkan", "Canceled")
        }
        row.status.setTextColor(
            if (r.state == DState.FAILED || r.state == DState.CANCELED) Color.rgb(0xE5, 0x39, 0x35)
            else themeColor(com.google.android.material.R.attr.colorOnSurface, Color.DKGRAY)
        )
        val showBar = r.state == DState.RUNNING || r.state == DState.PAUSED || r.state == DState.QUEUED
        row.bar.visibility = if (showBar) View.VISIBLE else View.GONE
        row.bar.isIndeterminate = r.state == DState.RUNNING && pct < 0
        if (pct >= 0) row.bar.progress = pct

        fun set(b: MaterialButton, label: String, action: () -> Unit) {
            b.visibility = View.VISIBLE
            b.text = label
            b.setOnClickListener { action() }
        }
        val again = tr("Ulangi", "Retry")
        val delete = tr("Hapus", "Delete")
        val cancel = tr("Batal", "Cancel")
        when (r.state) {
            DState.RUNNING, DState.QUEUED -> {
                set(row.primary, tr("Jeda", "Pause")) { DownloadService.pause(r.id) }
                set(row.secondary, cancel) { DownloadService.cancel(this, r.id) }
            }
            DState.PAUSED -> {
                set(row.primary, tr("Lanjut", "Resume")) { DownloadService.resume(this, r.id) }
                set(row.secondary, cancel) { DownloadService.cancel(this, r.id) }
            }
            DState.FAILED, DState.CANCELED -> {
                set(row.primary, again) { DownloadService.resume(this, r.id) }
                set(row.secondary, delete) { DownloadService.delete(this, r.id) }
            }
            DState.DONE -> {
                set(row.primary, tr("Buka", "Open")) { open(r) }
                set(row.secondary, delete) { DownloadService.delete(this, r.id) }
            }
        }
        v.setOnLongClickListener {
            copyText(r.url)
            true
        }
    }

    private fun open(r: DRecord) {
        try {
            startActivity(
                Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(r.outUri), Util.mime(r.name))
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
        } catch (e: Exception) {
            toast(tr("Tidak ada aplikasi untuk membuka file ini", "No app can open this file"))
        }
    }
}

// ======================= History =======================

class HistoryActivity : AppCompatActivity() {

    private lateinit var listAdapter: SimpleList<HEntry>
    private lateinit var empty: TextView
    private lateinit var search: EditText
    private val fmt = SimpleDateFormat("dd MMM yyyy, HH:mm", Locale.getDefault())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        search = EditText(this).apply {
            hint = tr("Cari riwayat", "Search history")
            setSingleLine()
            textSize = 14f
            background = rounded(themeColor(com.google.android.material.R.attr.colorSurfaceVariant, Color.LTGRAY), 22)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) = refresh()
            })
        }
        col.addView(search, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(dp(12), dp(4), dp(12), dp(4))
        })
        val frame = FrameLayout(this)
        listAdapter = SimpleList(create = { createRow() }, bind = { v, e -> bind(v, e) })
        frame.addView(RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@HistoryActivity)
            adapter = listAdapter
        })
        empty = TextView(this).apply {
            gravity = Gravity.CENTER
            alpha = 0.7f
        }
        frame.addView(empty)
        col.addView(frame, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        val bar = screen(tr("Riwayat", "History"), col)
        bar.menu.add(tr("Hapus riwayat…", "Clear history…")).setOnMenuItemClickListener {
            askClear()
            true
        }
        refresh()
    }

    private fun askClear() {
        val h = 3_600_000L
        val ranges = listOf(
            tr("1 jam terakhir", "Last hour") to h,
            tr("24 jam terakhir", "Last 24 hours") to 24 * h,
            tr("3 hari terakhir", "Last 3 days") to 72 * h,
            tr("7 hari terakhir", "Last 7 days") to 168 * h,
            tr("30 hari terakhir", "Last 30 days") to 720 * h,
            tr("Semua waktu", "All time") to 0L
        )
        AlertDialog.Builder(this)
            .setTitle(tr("Hapus riwayat & saran pencarian", "Clear history & search suggestions"))
            .setItems(ranges.map { it.first }.toTypedArray()) { _, which ->
                val (label, ms) = ranges[which]
                AlertDialog.Builder(this)
                    .setTitle(tr("Hapus riwayat?", "Clear history?"))
                    .setMessage(label)
                    .setPositiveButton(tr("Hapus", "Clear")) { _, _ ->
                        HistoryRepo.clear(ms)
                        search.setText("")
                        refresh()
                        toast(tr("Riwayat dihapus", "History cleared"))
                    }
                    .setNegativeButton(tr("Batal", "Cancel"), null)
                    .show()
            }
            .show()
    }

    private fun refresh() {
        val list = HistoryRepo.search(search.text.toString(), 3000)
        listAdapter.items = list
        empty.text = if (search.text.isEmpty()) tr("Riwayat kosong", "No history") else tr("Tidak ditemukan", "Nothing found")
        empty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun createRow(): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(10), dp(16), dp(10))
        layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        val tv = android.util.TypedValue()
        context.theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
        setBackgroundResource(tv.resourceId)
        addView(TextView(context).apply { textSize = 15f; maxLines = 1; setTypeface(typeface, Typeface.BOLD) })
        addView(TextView(context).apply { textSize = 12f; maxLines = 1; alpha = 0.7f })
        addView(TextView(context).apply { textSize = 11f; alpha = 0.55f })
    }

    private fun bind(v: View, e: HEntry) {
        val box = v as LinearLayout
        (box.getChildAt(0) as TextView).text = e.title.ifEmpty { e.url }
        (box.getChildAt(1) as TextView).text = e.url
        (box.getChildAt(2) as TextView).text = fmt.format(Date(e.time))
        v.setOnClickListener {
            startActivity(Intent(this, MainActivity::class.java).putExtra("url", e.url)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            finish()
        }
        v.setOnLongClickListener {
            AlertDialog.Builder(this)
                .setTitle(e.title.ifEmpty { e.url })
                .setItems(arrayOf(tr("Salin link", "Copy link"), tr("Hapus dari riwayat", "Remove from history"))) { _, which ->
                    if (which == 0) copyText(e.url) else {
                        HistoryRepo.remove(e)
                        refresh()
                    }
                }.show()
            true
        }
    }
}

// ======================= Settings =======================

class SettingsActivity : AppCompatActivity() {

    private lateinit var box: LinearLayout
    private var bubbleSwitch: MaterialSwitch? = null
    private var waitingOverlay = false
    private var pickingKey = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AdBlock.load(this)
        val scroll = ScrollView(this)
        box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4), 0, dp(24))
        }
        scroll.addView(box)
        screen(tr("Pengaturan", "Settings"), scroll)
        build()
    }

    override fun onResume() {
        super.onResume()
        if (waitingOverlay) {
            waitingOverlay = false
            if (Settings.canDrawOverlays(this)) {
                Prefs.setBubble(this, true)
                FloatingService.start(this)
            }
            bubbleSwitch?.isChecked = Prefs.bubble(this)
        }
    }

    @Deprecated("Ringtone picker result")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 77 && resultCode == RESULT_OK && pickingKey.isNotEmpty()) {
            @Suppress("DEPRECATION")
            val uri = data?.getParcelableExtra<Uri>(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
            Prefs.setStr(this, pickingKey, uri?.toString() ?: "")
            build()
        }
    }

    private fun build() {
        box.removeAllViews()

        header(tr("Tampilan", "Appearance"))
        val themes = listOf(tr("Ikuti sistem", "Follow system"), tr("Terang", "Light"), tr("Gelap", "Dark"))
        choice(tr("Tema", "Theme"), listOf(0, 1, 2), Prefs.theme(this), { themes[it] }) { Prefs.setTheme(this, it) }
        val langs = listOf(tr("Ikuti sistem", "Follow system"), "Bahasa Indonesia", "English")
        choice(tr("Bahasa", "Language"), listOf(0, 1, 2), Prefs.lang(this), { langs[it] }) {
            Prefs.setLang(this, it)
            App.createChannels(this)
            recreate()
        }

        header(tr("Penangkap media", "Media capture"))
        val sw = MaterialSwitch(this).apply { isChecked = Prefs.bubble(this@SettingsActivity) }
        bubbleSwitch = sw
        item(tr("Bubble melayang", "Floating bubble"),
            tr("Tampil di atas aplikasi lain. Salin link lalu ketuk bubble.", "Shows over other apps. Copy a link, then tap the bubble."), sw) {
            sw.isChecked = !sw.isChecked
        }
        sw.setOnCheckedChangeListener { _, on ->
            if (on == Prefs.bubble(this)) return@setOnCheckedChangeListener
            if (on) {
                if (Settings.canDrawOverlays(this)) {
                    Prefs.setBubble(this, true)
                    FloatingService.start(this)
                } else {
                    waitingOverlay = true
                    sw.isChecked = false
                    toast(tr("Izinkan \"Tampilkan di atas aplikasi lain\" untuk Kyp CM", "Allow \"Display over other apps\" for Kyp CM"))
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                }
            } else {
                Prefs.setBubble(this, false)
                FloatingService.stop(this)
            }
        }
        toggle(tr("Animasi saat media tertangkap", "Animation when media is captured"),
            tr("Tombol & bubble memantul, muncul label +1", "Button & bubble bounce with a +1 label"), "animCapture", true)
        choice(tr("Ukuran minimum gambar", "Minimum image size"), listOf(100, 200, 400, 600), Prefs.minImagePx(this), { "$it px" }) {
            Prefs.setMinImagePx(this, it)
        }
        item(tr("Halaman awal", "Home page"), Prefs.home(this)) { editHome() }

        header(tr("Info media yang ditampilkan", "Media info to show"))
        toggle(tr("Jenis media", "Media type"), "Video / HLS / " + tr("Gambar", "Image"), "showType", true)
        toggle(tr("Resolusi", "Resolution"), "1920×1080", "showRes", true)
        toggle(tr("Durasi", "Duration"), "3:21", "showDur", true)
        toggle(tr("Ukuran file", "File size"), "24.5 MB", "showSize", true)
        toggle(tr("Estimasi waktu unduh", "Estimated download time"),
            tr("Dihitung dari kecepatan unduh rata-rata", "Based on your average download speed"), "showEta", true)
        toggle(tr("Sumber situs", "Source site"), "example.com", "showSource", false)
        toggle(tr("Thumbnail gambar", "Image thumbnails"), tr("Pratinjau kecil di daftar", "Small preview in the list"), "showThumb", true)

        header(tr("Privasi & pemblokir", "Privacy & blocking"))
        toggle(tr("Mode incognito", "Incognito mode"),
            tr("Riwayat, cookie & cache tidak disimpan. Ikon berkedip saat aktif.", "History, cookies & cache are not saved. The icon blinks while on."), "incognito", false)
        toggle(tr("Blokir iklan", "Block ads"), tr("Iklan banner, video & skrip iklan", "Banner, video and script ads"), "adblock", true)
        toggle(tr("Blokir pop-up", "Block pop-ups"), tr("Tab/jendela baru yang terbuka sendiri", "New tabs/windows that open by themselves"), "popblock", true)
        toggle(tr("Blokir pelacak", "Block trackers"), tr("Analitik & pelacak pihak ketiga", "Third-party analytics & trackers"), "trackblock", true)
        toggle(tr("Blokir pengalihan paksa", "Block forced redirects"),
            tr("Cegah situs pindah ke domain lain tanpa ketukan", "Stop sites jumping to another domain without a tap"), "redirblock", false)
        item(tr("Total diblokir", "Total blocked"), "${maxOf(0L, AdBlock.blocked.get())} " + tr("item • ketuk untuk reset", "items • tap to reset")) {
            AdBlock.reset(this); build()
        }
        item(tr("Riwayat", "History"), tr("Lihat, cari & hapus per jam/hari/minggu/bulan", "View, search & clear by hour/day/week/month")) {
            startActivity(Intent(this, HistoryActivity::class.java))
        }

        header(tr("Unduhan", "Downloads"))
        choice(tr("Koneksi per file (multi-part)", "Connections per file (multi-part)"), listOf(1, 2, 4, 6, 8), Prefs.threads(this),
            { tr("$it koneksi", "$it connections") }) { Prefs.setThreads(this, it) }
        choice(tr("Unduhan bersamaan", "Simultaneous downloads"), listOf(1, 2, 3, 4), Prefs.parallel(this),
            { "$it file" }) { Prefs.setParallel(this, it) }
        item(tr("Folder simpan", "Save folder"), "Download/KypCM/Video • Gambar • Audio") { }

        header(tr("Notifikasi unduhan selesai", "Download complete notification"))
        toggle(tr("Tampilkan notifikasi", "Show notification"), null, "nDone", true)
        sound(tr("Suara", "Sound"), "sDone")
        toggle(tr("Getar", "Vibrate"), null, "vDone", true)
        toggle(tr("Notifikasi untuk gambar juga", "Also notify for images"), null, "nImages", false)

        header(tr("Notifikasi unduhan gagal", "Download failed notification"))
        toggle(tr("Tampilkan notifikasi", "Show notification"), null, "nFail", true)
        sound(tr("Suara", "Sound"), "sFail")
        toggle(tr("Getar", "Vibrate"), null, "vFail", true)

        header(tr("Gaya notifikasi", "Notification style"))
        toggle(tr("Muncul sebagai pop-up", "Show as pop-up"), tr("Notifikasi melayang di atas layar", "Heads-up banner at the top"), "nHeads", true)
        item(tr("Tes notifikasi", "Test notifications"), tr("Kirim contoh selesai & gagal", "Send a sample done & failed")) {
            Notifier.event(this, true, 9001, tr("Unduhan selesai", "Download complete"), "contoh_video.mp4", null)
            box.postDelayed({
                Notifier.event(this, false, 9002, tr("Unduhan gagal", "Download failed"), "contoh_video.mp4 • HTTP 403", null)
            }, 2500)
        }

        header(tr("Tentang", "About"))
        item("Kyp CM (Collect Media)", tr("Versi", "Version") + " ${BuildConfig.VERSION_NAME}\n© 2026 Kunang22") { }
    }

    private fun header(t: String) {
        box.addView(TextView(this).apply {
            text = t
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(themeColor(com.google.android.material.R.attr.colorTertiary, Color.DKGRAY))
            setPadding(dp(16), dp(18), dp(16), dp(6))
        })
    }

    private fun item(title: String, sub: String?, trailing: View? = null, onClick: () -> Unit) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
            val tv = android.util.TypedValue()
            context.theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
            setBackgroundResource(tv.resourceId)
            setOnClickListener { onClick() }
        }
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(this).apply { text = title; textSize = 16f })
        if (!sub.isNullOrEmpty()) texts.addView(TextView(this).apply { text = sub; textSize = 13f; alpha = 0.7f })
        row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (trailing != null) row.addView(trailing)
        box.addView(row)
    }

    private fun toggle(title: String, sub: String?, key: String, def: Boolean) {
        val sw = MaterialSwitch(this).apply { isChecked = Prefs.bool(this@SettingsActivity, key, def) }
        sw.setOnCheckedChangeListener { _, on -> Prefs.setBool(this, key, on) }
        item(title, sub, sw) { sw.isChecked = !sw.isChecked }
    }

    private fun sound(title: String, key: String) {
        val current = Prefs.str(this, key, "default")
        item(title, Notifier.soundTitle(this, current)) {
            pickingKey = key
            val existing: Uri? = when (current) {
                "" -> null
                "default" -> Settings.System.DEFAULT_NOTIFICATION_URI
                else -> Uri.parse(current)
            }
            val i = Intent(RingtoneManager.ACTION_RINGTONE_PICKER)
                .putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_NOTIFICATION)
                .putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, title)
                .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, true)
                .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
                .putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, existing)
            try {
                @Suppress("DEPRECATION")
                startActivityForResult(i, 77)
            } catch (e: Exception) {
                toast(tr("Pemilih nada tidak tersedia", "Sound picker not available"))
            }
        }
    }

    private fun choice(title: String, options: List<Int>, current: Int, label: (Int) -> String, save: (Int) -> Unit) {
        item(title, label(current)) {
            AlertDialog.Builder(this)
                .setTitle(title)
                .setSingleChoiceItems(options.map(label).toTypedArray(), options.indexOf(current)) { d, which ->
                    d.dismiss()
                    save(options[which])
                    build()
                }
                .show()
        }
    }

    private fun editHome() {
        val input = EditText(this).apply {
            setText(Prefs.home(this@SettingsActivity))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        }
        val wrap = LinearLayout(this).apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(input, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        AlertDialog.Builder(this)
            .setTitle(tr("Halaman awal", "Home page"))
            .setView(wrap)
            .setPositiveButton(tr("Simpan", "Save")) { _, _ ->
                var u = input.text.toString().trim()
                if (u.isNotEmpty()) {
                    if (!u.startsWith("http")) u = "https://$u"
                    Prefs.setHome(this, u)
                    build()
                }
            }
            .setNegativeButton(tr("Batal", "Cancel"), null)
            .show()
    }
}
