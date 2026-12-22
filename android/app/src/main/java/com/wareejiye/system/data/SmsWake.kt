package com.wareejiye.system.data

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.telecom.TelecomManager
import android.util.Log
import kotlinx.coroutines.delay

/**
 * SMS wake-up call (Settings → SMS wake-up call). When no payment SMS has come from 222 / 898 for [minutes], the phone
 * calls [number] (e.g. 130) for [seconds] and hangs up, which makes the network deliver waiting SMS. Repeats every
 * [minutes] while no payment SMS arrives.
 */
object SmsWake {
    private const val PREFS = "hage_sms_wake"
    private const val TAG = "HageSmsWake"

    private fun p(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun enabled(ctx: Context) = p(ctx).getBoolean("enabled", false)
    fun number(ctx: Context) = p(ctx).getString("number", "130").orEmpty()
    fun minutes(ctx: Context) = p(ctx).getInt("minutes", 10)
    fun seconds(ctx: Context) = p(ctx).getInt("seconds", 5)

    fun save(ctx: Context, enabled: Boolean, number: String, minutes: Int, seconds: Int) {
        p(ctx).edit().putBoolean("enabled", enabled).putString("number", number.trim())
            .putInt("minutes", minutes.coerceIn(1, 1440)).putInt("seconds", seconds.coerceIn(2, 60))
            .putLong("last_dial", System.currentTimeMillis()).apply()   // start counting from now
    }

    /** A payment SMS (222 / 898) arrived: restart the countdown. */
    fun markPayment(ctx: Context) = p(ctx).edit().putLong("last_payment", System.currentTimeMillis()).commit()

    fun lastDial(ctx: Context) = p(ctx).getLong("last_dial", 0L)

    /** Called from the monitor loop; dials when the quiet time has passed. [busy] = a bundle is being sent right now. */
    suspend fun checkAndDial(ctx: Context, busy: Boolean, paymentWaiting: suspend () -> Boolean = { false }) {
        if (!enabled(ctx) || busy || !SendSwitch.manualOn(ctx)) return
        val num = number(ctx).filter { it.isDigit() || it == '*' || it == '#' }
        if (num.isEmpty()) return
        val now = System.currentTimeMillis()
        val last = maxOf(p(ctx).getLong("last_payment", 0L), lastDial(ctx))
        if (now - last < minutes(ctx) * 60_000L) return
        p(ctx).edit().putLong("last_dial", now).apply()
        val telecom = ctx.getSystemService(TelecomManager::class.java) ?: return
        // Call from the SIM chosen in SIM Setting (the receiving Telesom SIM), never the default or the picker.
        val routes = com.wareejiye.system.HageApplication.instance.db.simRouteDao().getAll()
            .filter { it.enabled && it.subscription_id >= 0 }
        val route = routes.firstOrNull { it.network.equals("Telesom", true) && it.service != "Sender" }
            ?: routes.firstOrNull { it.network.equals("Telesom", true) } ?: routes.firstOrNull()
        val extras = route?.let { com.wareejiye.system.ussd.UssdExecutor(ctx, it.subscription_id).forcedSimExtras() }
        if (extras == null) { Log.w(TAG, "Wake-up call skipped: the SIM set in SIM Setting is off or missing"); return }
        try {
            Log.i(TAG, "No payment SMS for ${minutes(ctx)} min — calling $num for ${seconds(ctx)} s")
            DiagLog.info("Wake-up call to $num (no payment SMS for ${minutes(ctx)} min)")
            telecom.placeCall(Uri.fromParts("tel", num, null), extras)
            // Hang up as soon as a payment SMS arrives (or after the set seconds), so the bundle can be sent.
            val until = now + seconds(ctx) * 1000L
            while (System.currentTimeMillis() < until && p(ctx).getLong("last_payment", 0L) < now && !paymentWaiting()) delay(700)
            @Suppress("DEPRECATION")
            runCatching { telecom.endCall() }.onFailure { Log.w(TAG, "Could not hang up: ${it.message}"); DiagLog.error("Wake-up call: could not hang up", it) }
            delay(2500)   // let the line free up before any bundle USSD is dialled
        } catch (e: SecurityException) {
            Log.w(TAG, "Call permission missing: ${e.message}")
        }
    }
}
