package com.wareejiye.system.data

import android.content.Context
import java.time.Instant

/**
 * The header ON/OFF switch for automatic bundle sending.
 *  - OFF (manual): payments are still recorded as Pending orders, nothing is dialled.
 *  - Subscription expired / suspended / pending: sending is forced OFF (works offline from the cached expiry)
 *    and turns back ON by itself as soon as the renewal is synced.
 */
object SendSwitch {
    private const val PREFS = "hage_send_switch"
    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** The operator's own choice (default ON). */
    fun manualOn(ctx: Context): Boolean = prefs(ctx).getBoolean("on", true)   // header pill: OFF = no dialling, no SMS capture

    /** When it was last switched OFF (orders since then are "received while off"). */
    fun offSince(ctx: Context): String? = prefs(ctx).getString("off_since", null)

    fun setManual(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean("on", on).apply {
            if (!on) putString("off_since", Instant.now().toString())
        }.apply()
    }

    /** Subscription allows sending (cached; offline-safe). */
    fun subscriptionOk(ctx: Context): Boolean = BackendSync.sendingAllowed(ctx)

    /** Effective state used by the bundle engine. */
    fun isOn(ctx: Context): Boolean = manualOn(ctx) && subscriptionOk(ctx)

    /** Why it is off, for the header / Home banner; null when on. */
    fun offReason(ctx: Context): String? = when {
        !subscriptionOk(ctx) -> BackendSync.blockedReason(ctx).ifBlank { "Subscription ended — waiting for renewal from Wareejiye admin" }
        !manualOn(ctx) -> "Wareejiye is OFF — no dialling and payment SMS are not captured"
        else -> null
    }

    /** Engine side: only marks the start of a blocked period (does not consume the renewal). */
    fun markIfBlocked(ctx: Context) {
        if (!subscriptionOk(ctx) && !prefs(ctx).getBoolean("sub_blocked", false))
            prefs(ctx).edit().putBoolean("sub_blocked", true).putString("off_since", Instant.now().toString()).apply()
    }

    /** Remembers when the subscription blocked sending, so the renewal can be detected. */
    fun noteSubscription(ctx: Context): Boolean {
        val ok = subscriptionOk(ctx)
        val wasBlocked = prefs(ctx).getBoolean("sub_blocked", false)
        if (!ok && !wasBlocked) prefs(ctx).edit().putBoolean("sub_blocked", true).putString("off_since", Instant.now().toString()).apply()
        if (ok && wasBlocked) { prefs(ctx).edit().putBoolean("sub_blocked", false).apply(); return true }   // just renewed
        return false
    }
}
