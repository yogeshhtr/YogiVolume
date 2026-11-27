package com.yogi.volume

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/** Settings for the floating volume button. */
class MainActivity : AppCompatActivity() {
    private lateinit var col: LinearLayout
    private lateinit var am: AudioManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        window.statusBarColor = C.BG
        window.navigationBarColor = C.BG
        val sv = ScrollView(this)
        sv.setBackgroundColor(C.BG)
        col = vbox()
        col.setPadding(0, dp(24), 0, dp(24))
        sv.addView(col)
        setContentView(sv)
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
    }

    override fun onResume() {
        super.onResume()
        if (Store.bool("on", true)) { if (VolumeService.running) VolumeService.refresh(this) else VolumeService.start(this) }
        draw()
    }

    private fun changed() { VolumeService.refresh(this); draw() }

    private fun row(c: LinearLayout, title: String, opts: List<String>, sel: Int, f: (Int) -> Unit) {
        c.addView(label(title, 14f, C.SUB).lin(t = dp(12)))
        val r = hbox()
        opts.forEachIndexed { i, o -> r.addView(chip(o, i == sel) { f(i); changed() }) }
        c.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(r) }.lin(t = dp(4)))
    }

    private fun onOff(c: LinearLayout, title: String, key: String, def: Boolean) =
        row(c, title, listOf("On", "Off"), if (Store.bool(key, def)) 0 else 1) { Store.setBool(key, it == 0) }

    private fun draw() {
        col.removeAllViews()
        col.addView(label("🔊 Yogi Volume", 28f, C.ACCENT, true).apply { gravity = Gravity.CENTER })
        col.addView(label("A floating volume button on top of every app", 14f, C.SUB).apply { gravity = Gravity.CENTER }.lin(b = dp(8)))

        val overlay = VolumeService.canOverlay(this)
        if (!overlay) {
            val pc = card(0xFF4A1F1F.toInt())
            pc.addView(label("Step 1: allow \"Display over other apps\"", 17f, C.TEXT, true))
            pc.addView(label("Android needs this so the volume button can float over YouTube, WhatsApp and every other app. Find Yogi Volume in the list and switch it on.", 14f, C.SUB).lin(t = dp(6)))
            pc.addView(button("Allow") {
                try { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) }
                catch (_: Exception) { try { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)) } catch (_: Exception) {} }
            }.lin(t = dp(10)))
            col.addView(pc)
        }

        val on = Store.bool("on", true)
        val sc = card()
        sc.addView(label(if (on && overlay) "✅ The floating button is ON" else if (on) "⏳ Waiting for permission" else "⏸ The floating button is OFF", 17f, C.TEXT, true))
        sc.addView(label("Tap it to open the volume panel · drag it to move · hold it to mute", 13f, C.SUB).lin(t = dp(4)))
        sc.addView(button(if (on) "Turn off" else "Turn on", if (on) C.CARD2 else C.ACCENT, if (on) C.TEXT else android.graphics.Color.BLACK) {
            if (on) VolumeService.stop(this) else VolumeService.start(this)
            col.postDelayed({ draw() }, 300)
        }.lin(t = dp(10)))
        col.addView(sc)

        // try it here too
        val tc = card()
        tc.addView(label("Volume right now", 15f, C.SUB, true))
        for ((s, em, name) in VolumeService.STREAMS.take(4)) {
            val r = hbox()
            r.setPadding(0, dp(4), 0, dp(4))
            r.addView(label("$em $name", 16f, C.TEXT).lin(0, WRAP, 1f))
            val lv = label("", 16f, C.ACCENT, true).apply { gravity = Gravity.CENTER }
            fun show() { val m = am.getStreamMaxVolume(s); lv.text = if (m > 0) "${am.getStreamVolume(s) * 100 / m}%" else "–" }
            fun step(d: Int) {
                try { am.setStreamVolume(s, (am.getStreamVolume(s) + d * Store.int("step", 1)).coerceIn(0, am.getStreamMaxVolume(s)), 0) }
                catch (_: Exception) { toast("Android needs Do Not Disturb access for this") }
                show()
            }
            show()
            r.addView(small("－") { step(-1) })
            r.addView(lv, LinearLayout.LayoutParams(dp(60), WRAP))
            r.addView(small("＋") { step(1) })
            tc.addView(r)
        }
        col.addView(tc)

        val lc = card()
        lc.addView(label("LOOK", 13f, C.ACCENT, true))
        row(lc, "Style", listOf("🔵 Floating bubble", "▮ Side bar"), Store.int("style", 0)) { Store.setInt("style", it) }
        row(lc, "Size", listOf("Tiny", "Small", "Medium"), Store.int("size", 1)) { Store.setInt("size", it) }
        row(lc, "See-through", listOf("Solid", "A little", "Half", "Very", "Extreme"), Store.int("alpha", 0)) { Store.setInt("alpha", it) }
        row(lc, "Background", listOf("Dark", "Glass", "Clear (icon only)"), Store.int("bg", 1)) { Store.setInt("bg", it) }
        row(lc, "Side of the screen", listOf("Right", "Left"), Store.int("side", 0)) { Store.setInt("side", it) }
        if (Store.int("style", 0) == 1) {
            row(lc, "Side bar height on screen", listOf("Top", "Middle", "Bottom"), Store.int("bar_pos", 1)) { Store.setInt("bar_pos", it) }
            lc.addView(label("Slide up or down on the bar to change the volume; tap it for the panel.", 13f, C.SUB).lin(t = dp(6)))
        }
        col.addView(lc)

        val pc = card()
        pc.addView(label("VOLUME PANEL", 13f, C.ACCENT, true))
        pc.addView(label("Sounds in the panel", 14f, C.SUB).lin(t = dp(12)))
        val sr = hbox()
        for ((s, em, name) in VolumeService.STREAMS) {
            val k = "st_$s"
            val sel = Store.bool(k, s != AudioManager.STREAM_NOTIFICATION)
            sr.addView(chip("$em $name", sel) { Store.setBool(k, !sel); changed() })
        }
        pc.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(sr) }.lin(t = dp(4)))
        row(pc, "Each ＋ / － press changes", listOf("1 step", "2 steps", "3 steps"), Store.int("step", 1) - 1) { Store.setInt("step", it + 1) }
        row(pc, "Panel closes by itself after", listOf("3 sec", "5 sec", "10 sec"), Store.int("autohide", 1)) { Store.setInt("autohide", it) }
        onOff(pc, "Use Android's own volume bar instead of this panel", "sys_ui", false)
        col.addView(pc)

        val mc = card()
        mc.addView(label("MORE", 13f, C.ACCENT, true))
        onOff(mc, "Volume buttons in the notification", "notif_ctrl", true)
        onOff(mc, "Start when the phone starts", "boot", true)
        onOff(mc, "Hide when the phone is sideways (videos, games)", "hide_land", false)
        if (Build.VERSION.SDK_INT >= 23) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            if (!pm.isIgnoringBatteryOptimizations(packageName)) {
                mc.addView(label("Some phones close background apps to save battery, and the button disappears. Allow Yogi Volume to keep running:", 13f, C.SUB).lin(t = dp(12)))
                mc.addView(button("🔋 Keep it running", C.CARD2, C.TEXT) {
                    try { startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))) }
                    catch (_: Exception) { try { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } catch (_: Exception) {} }
                }.lin(t = dp(8)))
            }
        }
        if (Build.VERSION.SDK_INT >= 24)
            mc.addView(label("Tip: pull down the quick settings, tap ✏ and add the \"Yogi Volume\" tile to turn the button on or off quickly.", 13f, C.SUB).lin(t = dp(12)))
        col.addView(mc)
    }

    private fun small(s: String, f: () -> Unit): TextView = label(s, 20f, C.TEXT, true).apply {
        gravity = Gravity.CENTER
        background = ripple(C.CARD2, 20f)
        setOnClickListener { f() }
        layoutParams = LinearLayout.LayoutParams(dp(44), dp(40))
    }
}
