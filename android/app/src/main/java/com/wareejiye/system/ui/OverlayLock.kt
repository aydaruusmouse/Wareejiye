package com.wareejiye.system.ui

import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import com.wareejiye.system.R
import com.wareejiye.system.data.DialLock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Shows the "Sending…" lock as a SYSTEM overlay — over any app and from a locked/off screen — and wakes
 * the screen while a payout (or refund) dials, so an SMS-only send (which fires instantly in the
 * background) still locks the screen and runs the USSD reliably. Needs the "display over other apps"
 * permission; without it, nothing is shown here and the in-app overlay (MainActivity) is the fallback.
 */
object OverlayLock {
    private var started = false
    private var view: View? = null
    private var wm: WindowManager? = null
    private var wakeLock: PowerManager.WakeLock? = null

    fun canOverlay(ctx: Context): Boolean = Settings.canDrawOverlays(ctx)

    /** Start observing the dial lock once (from the foreground service). Safe to call repeatedly. */
    fun start(ctx: Context) {
        if (started) return
        started = true
        val app = ctx.applicationContext
        CoroutineScope(SupervisorJob() + Dispatchers.Main).launch {
            DialLock.state.collect { s ->
                if (s != null) show(app, s.title, s.detail) else hide()
            }
        }
    }

    private fun show(ctx: Context, title: String, detail: String) {
        if (!canOverlay(ctx)) return   // permission not granted → fall back to the in-app overlay (MainActivity)
        val mgr = ctx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        if (view == null) {
            // Inflate under the app's Material theme explicitly: the application context's theme is not
            // reliably the manifest theme on some OEM builds, so the Material widgets in this layout
            // (MaterialCardView, LinearProgressIndicator) can't resolve their attributes and inflation
            // throws — which left the screen unlocked during sends. A ContextThemeWrapper fixes that.
            val themed = android.view.ContextThemeWrapper(ctx, R.style.Theme_HageSystem)
            val v = runCatching { LayoutInflater.from(themed).inflate(R.layout.overlay_ussd_running, null) }
                .onFailure { android.util.Log.e("OverlayLock", "overlay inflate failed", it) }.getOrNull() ?: return
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE
            val flags = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or          // don't steal focus from the USSD dialog
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                type, flags, PixelFormat.TRANSLUCENT)
            val added = runCatching { mgr.addView(v, lp) }.onFailure { android.util.Log.e("OverlayLock", "overlay addView failed", it) }.isSuccess
            if (!added) return
            view = v; wm = mgr
            // Wake the screen so the USSD accessibility runs (SMS-only fires with the screen off).
            runCatching {
                val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
                @Suppress("DEPRECATION")
                wakeLock = pm.newWakeLock(PowerManager.FULL_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE, "wareejiye:send")
                    .also { it.acquire(60_000L) }
            }
        }
        view?.findViewById<TextView>(R.id.textLockTitle)?.text = title
        view?.findViewById<TextView>(R.id.textLockDetail)?.text = detail
    }

    private fun hide() {
        view?.let { v -> runCatching { wm?.removeView(v) } }
        view = null; wm = null
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wakeLock = null
    }
}
