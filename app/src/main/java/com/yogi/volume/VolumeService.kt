package com.yogi.volume

import android.animation.ValueAnimator
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import kotlin.math.abs
import kotlin.math.roundToInt

/** Keeps the floating volume button on top of every app, plus volume buttons in the notification. */
class VolumeService : Service() {
    companion object {
        const val UP = "com.yogi.volume.UP"
        const val DOWN = "com.yogi.volume.DOWN"
        const val MUTE = "com.yogi.volume.MUTE"
        const val STOP = "com.yogi.volume.STOP"
        const val REFRESH = "com.yogi.volume.REFRESH"
        @Volatile var running = false

        val STREAMS = listOf(
            Triple(AudioManager.STREAM_MUSIC, "🎵", "Media"),
            Triple(AudioManager.STREAM_RING, "🔔", "Ring"),
            Triple(AudioManager.STREAM_VOICE_CALL, "📞", "Call"),
            Triple(AudioManager.STREAM_ALARM, "⏰", "Alarm"),
            Triple(AudioManager.STREAM_NOTIFICATION, "💬", "Notification"))

        fun shown(): List<Triple<Int, String, String>> {
            val l = STREAMS.filter { Store.bool("st_${it.first}", it.first != AudioManager.STREAM_NOTIFICATION) }
            return l.ifEmpty { STREAMS.take(1) }
        }

        fun canOverlay(ctx: Context) = Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(ctx)

        fun start(ctx: Context) {
            Store.init(ctx)
            Store.setBool("on", true)
            val i = Intent(ctx, VolumeService::class.java)
            try { if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i) } catch (_: Exception) {}
        }

        fun stop(ctx: Context) {
            Store.init(ctx)
            Store.setBool("on", false)
            try { ctx.stopService(Intent(ctx, VolumeService::class.java)) } catch (_: Exception) {}
        }

        fun refresh(ctx: Context) {
            if (running) try { ctx.startService(Intent(ctx, VolumeService::class.java).setAction(REFRESH)) } catch (_: Exception) {}
        }
    }

    private lateinit var wm: WindowManager
    private lateinit var am: AudioManager
    private val h = Handler(Looper.getMainLooper())
    private var handle: View? = null
    private var handleLp: WindowManager.LayoutParams? = null
    private var icon: TextView? = null
    private var panel: View? = null
    private var slider: VSlider? = null
    private var pct: TextView? = null
    private var muteBtn: TextView? = null
    private var streamBtn: TextView? = null
    private val streamViews = ArrayList<Pair<Int, TextView>>()
    private var stream = AudioManager.STREAM_MUSIC
    private var lastOutside = 0L
    private val hideRun = Runnable { hidePanel() }
    private val volRx = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { h.post { updateUi() } }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Store.init(this)
        running = true
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val n = notif()
        try {
            if (Build.VERSION.SDK_INT >= 34) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(1, n)
        } catch (_: Exception) {}
        val f = IntentFilter("android.media.VOLUME_CHANGED_ACTION")
        try {
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(volRx, f, Context.RECEIVER_EXPORTED) else registerReceiver(volRx, f)
        } catch (_: Exception) {}
        showHandle()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            UP -> change(1)
            DOWN -> change(-1)
            MUTE -> toggleMute(stream)
            STOP -> { Store.setBool("on", false); stopSelf() }
            REFRESH -> { hidePanel(); showHandle() }
            else -> if (handle == null) showHandle()
        }
        return START_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        hidePanel()
        showHandle()
    }

    override fun onDestroy() {
        running = false
        hidePanel()
        removeHandle()
        try { unregisterReceiver(volRx) } catch (_: Exception) {}
        super.onDestroy()
    }

    // ================================================================= volume

    private fun flags(): Int = if (Store.bool("sys_ui", false)) AudioManager.FLAG_SHOW_UI else 0

    private fun setVol(st: Int, v: Int) {
        try { am.setStreamVolume(st, v, flags()) }
        catch (_: SecurityException) { toast("Android needs \"Do Not Disturb\" access to silence this") }
        catch (_: Exception) {}
        updateUi()
    }

    private fun change(d: Int) {
        val step = Store.int("step", 1)
        val max = am.getStreamMaxVolume(stream)
        setVol(stream, (am.getStreamVolume(stream) + d * step).coerceIn(0, max))
    }

    private fun toggleMute(st: Int) {
        val v = am.getStreamVolume(st)
        val max = am.getStreamMaxVolume(st)
        if (v > 0) { Store.setInt("last_$st", v); setVol(st, 0) }
        else setVol(st, Store.int("last_$st", (max + 1) / 2).coerceIn(1, max))
    }

    private fun level(st: Int): Int {
        val max = am.getStreamMaxVolume(st)
        return if (max <= 0) 0 else (am.getStreamVolume(st) * 100f / max).roundToInt()
    }

    private fun updateUi() {
        val max = am.getStreamMaxVolume(stream)
        val v = am.getStreamVolume(stream)
        slider?.let { it.max = max; it.value = v; it.invalidate() }
        pct?.text = "${level(stream)}%"
        muteBtn?.text = if (v == 0) "🔈" else "🔇"
        for ((s, tv) in streamViews) tv.background = rounded(if (s == stream) C.ACCENT else 0x22FFFFFF, dpf(14f))
        streamBtn?.text = STREAMS.firstOrNull { it.first == stream }?.second ?: "🎵"
        icon?.text = if (am.getStreamVolume(AudioManager.STREAM_MUSIC) == 0) "🔇" else "🔊"
        try { (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(1, notif()) } catch (_: Exception) {}
    }

    // ================================================================= notification

    private fun pi(action: String, code: Int): PendingIntent = PendingIntent.getService(this, code,
        Intent(this, VolumeService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun notif(): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel("vol") == null) {
            nm.createNotificationChannel(NotificationChannel("vol", "Volume controls", NotificationManager.IMPORTANCE_LOW).apply {
                setShowBadge(false); setSound(null, null)
            })
        }
        val name = STREAMS.firstOrNull { it.first == stream }?.third ?: "Media"
        val am2 = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val muted = am2.getStreamVolume(stream) == 0
        val b = NotificationCompat.Builder(this, "vol")
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Yogi Volume")
            .setContentText("$name volume ${if (::am.isInitialized) level(stream) else 0}%")
            .setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        if (Store.bool("notif_ctrl", true)) {
            b.addAction(0, "－  Down", pi(DOWN, 1))
            b.addAction(0, if (muted) "🔈 Unmute" else "🔇 Mute", pi(MUTE, 2))
            b.addAction(0, "＋  Up", pi(UP, 3))
        }
        return b.build()
    }

    // ================================================================= the floating button

    private fun type(): Int = if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE

    private fun sw() = resources.displayMetrics.widthPixels
    private fun sh() = resources.displayMetrics.heightPixels

    private fun removeHandle() {
        handle?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        handle = null; handleLp = null; icon = null
    }

    /** 0 dark, 1 glass, 2 clear */
    private fun bg() = Store.int("bg", 1).coerceIn(0, 2)
    private fun seeThrough() = listOf(1f, 0.8f, 0.6f, 0.4f, 0.2f)[Store.int("alpha", 0).coerceIn(0, 4)]
    /** Android's own volume bar instead of ours */
    private fun systemPanel() = Store.bool("sys_ui", false)

    private fun showHandle() {
        removeHandle()
        if (!canOverlay(this) || !Store.bool("on", true)) { updateUi(); return }
        if (Store.bool("hide_land", false) && resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) { updateUi(); return }
        val right = Store.int("side", 0) == 0
        val sz = Store.int("size", 1).coerceIn(0, 2)
        val lp = WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, type(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT)
        lp.gravity = Gravity.TOP or Gravity.LEFT
        val v: View
        if (Store.int("style", 0) == 1) {
            // side bar: a thin strip at the edge; slide on it to change the volume
            val w = dp(20); val hh = dp(listOf(70, 95, 125)[sz])
            val f = FrameLayout(this)
            val strip = View(this)
            strip.background = rounded(when (bg()) { 0 -> 0xDDFF9F1C.toInt(); 1 -> 0x88FF9F1C.toInt(); else -> 0x55FFFFFF }, dpf(3f))
            f.addView(strip, FrameLayout.LayoutParams(dp(4), FrameLayout.LayoutParams.MATCH_PARENT, if (right) Gravity.RIGHT else Gravity.LEFT)
                .apply { setMargins(dp(2), 0, dp(2), 0) })
            lp.width = w; lp.height = hh
            lp.x = if (right) sw() - w else 0
            lp.y = when (Store.int("bar_pos", 1)) { 0 -> sh() / 6; 2 -> sh() * 2 / 3; else -> sh() / 2 - hh / 2 }
            barTouch(f)
            v = f
        } else {
            // the floating bubble: drag it anywhere, it snaps to the nearest side
            val size = dp(listOf(30, 38, 46)[sz])
            val t = TextView(this)
            t.text = "🔊"
            t.gravity = Gravity.CENTER
            t.setTextSize(TypedValue.COMPLEX_UNIT_PX, size * 0.48f)
            when (bg()) {
                0 -> t.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xEE222222.toInt()); setStroke(dp(1), 0x66FFFFFF) }
                1 -> t.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x55222222); setStroke(dp(1), 0x44FFFFFF) }
                else -> t.setShadowLayer(dpf(3f), 0f, 0f, 0xCC000000.toInt())   // clear: just the icon
            }
            lp.width = size; lp.height = size
            lp.x = if (right) sw() - size else 0
            lp.y = Store.int("y", sh() / 3).coerceIn(0, maxOf(0, sh() - size))
            icon = t
            bubbleTouch(t, lp)
            v = t
        }
        v.alpha = seeThrough()
        try { wm.addView(v, lp); handle = v; handleLp = lp } catch (_: Exception) {}
        updateUi()
    }

    private fun safeUpdate(v: View, lp: WindowManager.LayoutParams) {
        try { if (v.isAttachedToWindow) wm.updateViewLayout(v, lp) } catch (_: Exception) {}
    }

    private fun bubbleTouch(v: View, lp: WindowManager.LayoutParams) {
        val slop = dp(8)
        var sx = 0f; var sy = 0f; var ox = 0; var oy = 0
        var moved = false; var longDone = false
        val longRun = Runnable {
            longDone = true
            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            toggleMute(AudioManager.STREAM_MUSIC)
            toast(if (am.getStreamVolume(AudioManager.STREAM_MUSIC) == 0) "🔇 Media muted" else "🔊 Media on")
        }
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    sx = e.rawX; sy = e.rawY; ox = lp.x; oy = lp.y; moved = false; longDone = false
                    h.postDelayed(longRun, 650)
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - sx; val dy = e.rawY - sy
                    if (!moved && abs(dx) + abs(dy) > slop) { moved = true; h.removeCallbacks(longRun); hidePanel() }
                    if (moved) { lp.x = ox + dx.toInt(); lp.y = oy + dy.toInt(); safeUpdate(v, lp) }
                }
                MotionEvent.ACTION_UP -> {
                    h.removeCallbacks(longRun)
                    if (moved) snap(v, lp) else if (!longDone) tapHandle()
                }
                MotionEvent.ACTION_CANCEL -> { h.removeCallbacks(longRun); if (moved) snap(v, lp) }
            }
            true
        }
    }

    private fun snap(v: View, lp: WindowManager.LayoutParams) {
        val right = lp.x + v.width / 2 > sw() / 2
        Store.setInt("side", if (right) 0 else 1)
        lp.y = lp.y.coerceIn(0, maxOf(0, sh() - v.height))
        Store.setInt("y", lp.y)
        ValueAnimator.ofInt(lp.x, if (right) sw() - v.width else 0).apply {
            duration = 180
            addUpdateListener { lp.x = it.animatedValue as Int; safeUpdate(v, lp) }
            start()
        }
    }

    private fun barTouch(v: View) {
        var sy = 0f; var done = 0; var moved = false
        val stepPx = dp(22).toFloat()
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { sy = e.rawY; done = 0; moved = false }
                MotionEvent.ACTION_MOVE -> {
                    val dy = sy - e.rawY  // up = louder
                    if (!moved && abs(dy) > dp(10)) { moved = true; if (!systemPanel()) showPanel() }
                    if (moved) {
                        val want = (dy / stepPx).toInt()
                        if (want != done) { change(want - done); done = want; v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); bumpHide() }
                    }
                }
                MotionEvent.ACTION_UP -> if (!moved) tapHandle() else bumpHide()
            }
            true
        }
    }

    private fun tapHandle() {
        if (systemPanel()) {
            // only Android's own volume bar, not ours
            try { am.adjustStreamVolume(stream, AudioManager.ADJUST_SAME, AudioManager.FLAG_SHOW_UI) } catch (_: Exception) {}
            return
        }
        if (panel != null) hidePanel()
        else if (System.currentTimeMillis() - lastOutside > 400) showPanel()
    }

    // ================================================================= the volume panel

    /** panel scale follows the size setting: tiny, small, medium */
    private fun k() = listOf(0.8f, 0.9f, 1.05f)[Store.int("size", 1).coerceIn(0, 2)]
    private fun kd(v: Int) = dp((v * k()).roundToInt())

    private fun roundBtn(s: String, f: () -> Unit): TextView = label(s, 15f * k(), C.TEXT, true).apply {
        gravity = Gravity.CENTER
        background = ripple(0x22FFFFFF, 18f)
        setOnClickListener { performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); f(); bumpHide() }
        layoutParams = LinearLayout.LayoutParams(kd(34), kd(34)).apply { setMargins(0, dp(2), 0, dp(2)) }
    }

    private fun showPanel() {
        if (panel != null) { bumpHide(); return }
        val hv = handle ?: return
        val hl = handleLp ?: return
        val list = shown()
        if (list.none { it.first == stream }) stream = list.first().first
        // one slim column: sound type, +, slider, -, %, mute
        val root = vbox()
        root.gravity = Gravity.CENTER_HORIZONTAL
        root.background = rounded(when (bg()) { 0 -> 0xF2201A16.toInt(); 1 -> 0x99201A16.toInt(); else -> 0x40000000 }, dpf(20f))
        root.setPadding(dp(5), dp(6), dp(5), dp(6))
        root.alpha = maxOf(seeThrough(), 0.5f)
        streamViews.clear()
        streamBtn = null
        if (list.size > 1) {
            val sb = roundBtn("") {
                val i = list.indexOfFirst { it.first == stream }
                stream = list[(i + 1) % list.size].first
                updateUi()
            }
            root.addView(sb)
            streamBtn = sb
        }
        root.addView(roundBtn("＋") { change(1) })
        val sl = VSlider(this)
        sl.onChange = { v -> setVol(stream, v); bumpHide() }
        root.addView(sl, LinearLayout.LayoutParams(kd(30), kd(120)).apply { setMargins(0, dp(3), 0, dp(3)) })
        root.addView(roundBtn("－") { change(-1) })
        val p = label("", 11f * k(), C.TEXT, true).apply { gravity = Gravity.CENTER }
        root.addView(p, LinearLayout.LayoutParams(kd(40), WRAP))
        val mb = roundBtn("🔇") { toggleMute(stream) }
        root.addView(mb)
        root.setOnTouchListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_OUTSIDE) { lastOutside = System.currentTimeMillis(); hidePanel() }
            false
        }
        slider = sl; pct = p; muteBtn = mb
        root.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val ph = root.measuredHeight
        val right = Store.int("side", 0) == 0
        val plp = WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, type(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH, PixelFormat.TRANSLUCENT)
        plp.gravity = Gravity.TOP or (if (right) Gravity.RIGHT else Gravity.LEFT)
        plp.x = hv.width + dp(6)
        plp.y = (hl.y + hv.height / 2 - ph / 2).coerceIn(dp(24), maxOf(dp(24), sh() - ph - dp(24)))
        plp.windowAnimations = android.R.style.Animation_Toast
        try { wm.addView(root, plp); panel = root } catch (_: Exception) { slider = null; pct = null; muteBtn = null }
        updateUi()
        bumpHide()
    }

    private fun bumpHide() {
        h.removeCallbacks(hideRun)
        if (panel != null) h.postDelayed(hideRun, listOf(3000L, 5000L, 10000L)[Store.int("autohide", 1).coerceIn(0, 2)])
    }

    private fun hidePanel() {
        h.removeCallbacks(hideRun)
        panel?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        panel = null; slider = null; pct = null; muteBtn = null; streamBtn = null
        streamViews.clear()
    }
}

/** A big vertical volume slider: touch or drag anywhere on it. */
class VSlider(ctx: Context) : View(ctx) {
    var max = 15
    var value = 0
    var onChange: ((Int) -> Unit)? = null
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()

    override fun onDraw(c: Canvas) {
        val rad = width / 2f
        p.color = 0x22FFFFFF
        r.set(0f, 0f, width.toFloat(), height.toFloat())
        c.drawRoundRect(r, rad, rad, p)
        val f = if (max > 0) value.toFloat() / max else 0f
        if (f > 0f) {
            p.color = C.ACCENT
            r.set(0f, height * (1 - f), width.toFloat(), height.toFloat())
            c.drawRoundRect(r, rad, rad, p)
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val v = ((1f - e.y / height) * max).roundToInt().coerceIn(0, max)
                if (v != value) {
                    value = v
                    invalidate()
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    onChange?.invoke(v)
                }
            }
        }
        return true
    }
}
