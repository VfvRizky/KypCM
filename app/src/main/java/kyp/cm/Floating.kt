package kyp.cm

import android.app.Activity
import android.app.PendingIntent
import android.app.Service
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlin.math.abs

/**
 * Invisible activity opened by the bubble. Android 10+ only lets the focused app read the
 * clipboard, so this window takes focus for a moment, reads the copied link and hands it on.
 */
class ClipActivity : Activity() {
    private var handled = false

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || handled) return
        handled = true
        val cm = getSystemService(ClipboardManager::class.java)
        val clip = cm.primaryClip
        val text = if (clip != null && clip.itemCount > 0) clip.getItemAt(0).coerceToText(this).toString() else ""
        val url = MainActivity.extractUrl(text)
        val i = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (url != null && url != lastUrl) {
            lastUrl = url
            i.putExtra("url", url)
        } else {
            i.putExtra("openSheet", true)
        }
        startActivity(i)
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    companion object {
        private var lastUrl = ""
    }
}

class FloatingService : Service() {

    companion object {
        fun start(ctx: Context) = ContextCompat.startForegroundService(ctx, Intent(ctx, FloatingService::class.java))
        fun stop(ctx: Context) = ctx.stopService(Intent(ctx, FloatingService::class.java))
    }

    private var wm: WindowManager? = null
    private var bubble: TextView? = null
    private lateinit var params: WindowManager.LayoutParams
    private val handler = Handler(Looper.getMainLooper())
    private val listener: () -> Unit = { refresh() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        goForeground()
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }
        showBubble()
        CaptureStore.addListener(listener)
        DownloadRepo.addListener(listener)
        refresh()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        goForeground()
        return START_STICKY
    }

    override fun onDestroy() {
        CaptureStore.removeListener(listener)
        DownloadRepo.removeListener(listener)
        bubble?.let { try { wm?.removeView(it) } catch (_: Exception) { } }
        bubble = null
        super.onDestroy()
    }

    private fun goForeground() {
        val pi = PendingIntent.getActivity(
            this, 1, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(this, App.CH_BUBBLE)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(tr("Bubble Kyp CM aktif", "Kyp CM bubble is on"))
            .setContentText(tr("Salin link video lalu ketuk bubble. Tahan bubble untuk menutup.", "Copy a video link, then tap the bubble. Hold it to close."))
            .setOngoing(true)
            .setContentIntent(pi)
            .build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(2, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(2, n)
    }

    private fun showBubble() {
        val w = getSystemService(WindowManager::class.java)
        wm = w
        val size = dp(56)
        val tv = TextView(this).apply {
            text = "CM"
            gravity = Gravity.CENTER
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(0xFF212121.toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xF0FFB300.toInt())
                setStroke(dp(2), 0xFFFFFFFF.toInt())
            }
            elevation = dp(6).toFloat()
        }
        params = WindowManager.LayoutParams(
            size, size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = resources.displayMetrics.widthPixels - size - dp(8)
            y = resources.displayMetrics.heightPixels / 3
        }

        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        var longFired = false
        val longPress = Runnable {
            longFired = true
            toast(tr("Bubble ditutup", "Bubble closed"))
            Prefs.setBubble(this, false)
            stopSelf()
        }

        tv.setOnTouchListener { v, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY
                    startX = params.x; startY = params.y
                    moved = false; longFired = false
                    handler.postDelayed(longPress, 800)
                    v.animate().scaleX(0.9f).scaleY(0.9f).setDuration(80).start()
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (!moved && (abs(dx) > slop || abs(dy) > slop)) {
                        moved = true
                        handler.removeCallbacks(longPress)
                    }
                    if (moved) {
                        params.x = startX + dx.toInt()
                        params.y = startY + dy.toInt()
                        try { w.updateViewLayout(v, params) } catch (_: Exception) { }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(longPress)
                    v.animate().scaleX(1f).scaleY(1f).setDuration(80).start()
                    if (moved) snapToEdge(v)
                    else if (!longFired && e.action == MotionEvent.ACTION_UP) onTap()
                }
            }
            true
        }
        w.addView(tv, params)
        bubble = tv
    }

    private fun snapToEdge(v: android.view.View) {
        val screenW = resources.displayMetrics.widthPixels
        params.x = if (params.x + params.width / 2 < screenW / 2) dp(4) else screenW - params.width - dp(4)
        try { wm?.updateViewLayout(v, params) } catch (_: Exception) { }
    }

    private fun onTap() {
        startActivity(Intent(this, ClipActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private var lastCount = 0

    private fun refresh() {
        val tv = bubble ?: return
        val count = CaptureStore.size()
        if (count > lastCount && Prefs.bool(this, "animCapture", true)) {
            tv.animate().scaleX(1.3f).scaleY(1.3f).setDuration(120).withEndAction {
                tv.animate().scaleX(1f).scaleY(1f).setInterpolator(android.view.animation.OvershootInterpolator(3f)).setDuration(280).start()
            }.start()
        }
        lastCount = count
        val act = DownloadRepo.all().filter { it.state == DState.RUNNING }
        val pcts = act.map { it.percent() }.filter { it >= 0 }
        val n = CaptureStore.size()
        tv.text = when {
            pcts.isNotEmpty() -> "↓${pcts.sum() / pcts.size}%"
            act.isNotEmpty() -> "↓…"
            n > 0 -> n.toString()
            else -> "CM"
        }
    }
}
