package kyp.cm

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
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

private fun AppCompatActivity.screen(title: String, content: View): LinearLayout {
    val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    val bar = MaterialToolbar(this).apply {
        this.title = title
        setNavigationIcon(R.drawable.ic_back)
        setNavigationOnClickListener { finish() }
    }
    col.addView(bar)
    col.addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
    setContentView(col)
    return col
}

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
        val frame = android.widget.FrameLayout(this)
        listAdapter = SimpleList(create = { createRow() }, bind = { v, r -> bind(v, r) })
        val list = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@DownloadsActivity)
            adapter = listAdapter
            itemAnimator = null
        }
        empty = TextView(this).apply {
            text = "Belum ada unduhan"
            gravity = Gravity.CENTER
            alpha = 0.7f
        }
        frame.addView(list)
        frame.addView(empty)
        val col = screen("Unduhan", frame)
        (col.getChildAt(0) as MaterialToolbar).menu.add("Hapus riwayat selesai").setOnMenuItemClickListener {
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
        val amount = if (r.segMode) "Segmen ${r.done}/${r.total}"
        else if (r.total > 0) "${Util.humanSize(r.done)} / ${Util.humanSize(r.total)}"
        else Util.humanSize(r.done)
        row.status.text = when (r.state) {
            DState.QUEUED -> "Menunggu antrean"
            DState.RUNNING -> if (pct >= 0) "$amount • $pct%" else amount
            DState.PAUSED -> "Dijeda • $amount"
            DState.DONE -> "Selesai • ${Util.humanSize(r.total)} • Download/KypCM/${r.kind.folder}"
            DState.FAILED -> "Gagal: ${r.error}"
            DState.CANCELED -> "Dibatalkan"
        }
        row.status.setTextColor(
            if (r.state == DState.FAILED || r.state == DState.CANCELED) Color.rgb(0xE5, 0x39, 0x35)
            else themeColor(com.google.android.material.R.attr.colorOnSurface, Color.DKGRAY)
        )
        val showBar = r.state == DState.RUNNING || r.state == DState.PAUSED || r.state == DState.QUEUED
        row.bar.visibility = if (showBar) View.VISIBLE else View.GONE
        row.bar.isIndeterminate = r.state == DState.RUNNING && pct < 0
        if (pct >= 0) row.bar.progress = pct

        fun set(b: MaterialButton, label: String?, action: () -> Unit) {
            if (label == null) {
                b.visibility = View.GONE
            } else {
                b.visibility = View.VISIBLE
                b.text = label
                b.setOnClickListener { action() }
            }
        }
        when (r.state) {
            DState.RUNNING, DState.QUEUED -> {
                set(row.primary, "Jeda") { DownloadService.pause(r.id) }
                set(row.secondary, "Batal") { DownloadService.cancel(this, r.id) }
            }
            DState.PAUSED -> {
                set(row.primary, "Lanjut") { DownloadService.resume(this, r.id) }
                set(row.secondary, "Batal") { DownloadService.cancel(this, r.id) }
            }
            DState.FAILED -> {
                set(row.primary, "Ulangi") { DownloadService.resume(this, r.id) }
                set(row.secondary, "Hapus") { DownloadService.delete(this, r.id) }
            }
            DState.DONE -> {
                set(row.primary, "Buka") { open(r) }
                set(row.secondary, "Hapus") { DownloadService.delete(this, r.id) }
            }
            DState.CANCELED -> {
                set(row.primary, "Ulangi") { DownloadService.resume(this, r.id) }
                set(row.secondary, "Hapus") { DownloadService.delete(this, r.id) }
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
            toast("Tidak ada aplikasi untuk membuka file ini")
        }
    }
}

class SettingsActivity : AppCompatActivity() {

    private lateinit var box: LinearLayout
    private var bubbleSwitch: MaterialSwitch? = null
    private var waitingOverlay = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val scroll = ScrollView(this)
        box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4), 0, dp(24))
        }
        scroll.addView(box)
        screen("Pengaturan", scroll)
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

    private fun build() {
        box.removeAllViews()
        header("Penangkap media")
        val sw = MaterialSwitch(this).apply { isChecked = Prefs.bubble(this@SettingsActivity) }
        bubbleSwitch = sw
        item("Bubble melayang", "Tampil di atas aplikasi lain. Salin link lalu ketuk bubble.", sw) {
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
                    toast("Izinkan \"Tampilkan di atas aplikasi lain\" untuk Kyp CM")
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                }
            } else {
                Prefs.setBubble(this, false)
                FloatingService.stop(this)
            }
        }
        choice("Ukuran minimum gambar", listOf(100, 200, 400, 600), Prefs.minImagePx(this), { "$it px" }) {
            Prefs.setMinImagePx(this, it)
        }
        item("Halaman awal", Prefs.home(this)) { editHome() }

        header("Unduhan")
        choice("Koneksi per file (multi-part)", listOf(1, 2, 4, 6, 8), Prefs.threads(this), { "$it koneksi" }) {
            Prefs.setThreads(this, it)
        }
        choice("Unduhan bersamaan", listOf(1, 2, 3, 4), Prefs.parallel(this), { "$it file" }) {
            Prefs.setParallel(this, it)
        }
        item("Folder simpan", "Download/KypCM/Video • Gambar • Audio") { }

        header("Tampilan")
        val themes = listOf("Ikuti sistem", "Terang", "Gelap")
        choice("Tema", listOf(0, 1, 2), Prefs.theme(this), { themes[it] }) { Prefs.setTheme(this, it) }

        header("Tentang")
        item("Kyp CM (Collect Media)", "Versi 0.1.0\n© 2026 Kunang22") { }
    }

    private fun header(t: String) {
        box.addView(TextView(this).apply {
            text = t
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(themeColor(androidx.appcompat.R.attr.colorPrimary, Color.BLUE))
            setPadding(dp(16), dp(18), dp(16), dp(6))
        })
    }

    private fun item(title: String, sub: String, trailing: View? = null, onClick: () -> Unit) {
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
        texts.addView(TextView(this).apply { text = sub; textSize = 13f; alpha = 0.7f })
        row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (trailing != null) row.addView(trailing)
        box.addView(row)
    }

    private fun choice(title: String, options: List<Int>, current: Int, label: (Int) -> String, save: (Int) -> Unit) {
        item(title, label(current)) {
            AlertDialog.Builder(this)
                .setTitle(title)
                .setSingleChoiceItems(options.map(label).toTypedArray(), options.indexOf(current)) { d, which ->
                    save(options[which])
                    d.dismiss()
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
            .setTitle("Halaman awal")
            .setView(wrap)
            .setPositiveButton("Simpan") { _, _ ->
                var u = input.text.toString().trim()
                if (u.isNotEmpty()) {
                    if (!u.startsWith("http")) u = "https://$u"
                    Prefs.setHome(this, u)
                    build()
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }
}
