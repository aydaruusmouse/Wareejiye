package com.wareejiye.system.data

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.wareejiye.system.MainActivity
import com.wareejiye.system.R

/**
 * Phone notification when the Wareejiye subscription is expired / suspended / pending, or ends in a few days.
 * Shown at most once a day for the same message (and again whenever the message changes).
 */
object SubscriptionNotice {
    private const val CHANNEL = "hage_subscription"
    private const val ID = 4201
    private const val PREFS = "hage_subscription_notice"

    /**
     * One reminder per day at the admin-set time (e.g. 09:00): each of the last N days before expiry, each grace day,
     * and every day while sending is stopped. Also right away when sending becomes stopped.
     */
    fun check(ctx: Context) {
        val a = BackendSync.account(ctx) ?: return
        paymentReceived(ctx, a)
        val mgr = ctx.getSystemService(NotificationManager::class.java) ?: return
        if (!a.needsRenewal) { mgr.cancel(ID); return }
        val text = when {
            !a.allowed -> BackendSync.blockedReason(ctx).ifBlank { a.message }
            a.inGrace -> "Subscription expired — sending stops in ${a.graceDays + a.daysLeft} day(s). Renew now"
            a.daysLeft <= 0 -> "Subscription ends today — renew to keep sending"
            else -> "Subscription ends in ${a.daysLeft} day(s) — renew to keep sending"
        }
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val today = java.time.LocalDate.now().toString()
        val (hh, mm) = (a.renew?.remindTime ?: "09:00").split(":").let { (it.getOrNull(0)?.toIntOrNull() ?: 9) to (it.getOrNull(1)?.toIntOrNull() ?: 0) }
        val dueNow = !java.time.LocalTime.now().isBefore(java.time.LocalTime.of(hh.coerceIn(0, 23), mm.coerceIn(0, 59)))
        val justStopped = !a.allowed && p.getBoolean("was_allowed", true)
        p.edit().putBoolean("was_allowed", a.allowed).apply()
        val alreadyToday = p.getString("last_day", null) == today
        if (!justStopped && (alreadyToday || !dueNow)) return
        mgr.createNotificationChannel(NotificationChannel(CHANNEL, "Subscription", NotificationManager.IMPORTANCE_HIGH))
        val open = PendingIntent.getActivity(ctx, ID, Intent(ctx, com.wareejiye.system.RenewActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP), PendingIntent.FLAG_IMMUTABLE)
        val brand = ctx.getString(com.wareejiye.system.R.string.app_name)
        val title = when { !a.allowed -> "$brand: sending is stopped"; a.inGrace -> "$brand: subscription expired"; else -> "$brand: subscription ending soon" }
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText("$text\nTap to renew with ZAAD or eDahab."))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        runCatching { mgr.notify(ID, n) }.onSuccess { p.edit().putString("last_day", today).apply() }
    }

    /** Expiry moved forward (payment added) → "Payment received — active until …". */
    private fun paymentReceived(ctx: Context, a: BackendSync.Account) {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val last = p.getString("last_expiry", null)
        p.edit().putString("last_expiry", a.expiresAt).apply()
        if (last == null || a.expiresAt.isBlank()) return
        val newer = runCatching { java.time.Instant.parse(a.expiresAt).isAfter(java.time.Instant.parse(last).plusSeconds(3600)) }.getOrDefault(false)
        if (!newer) return
        val mgr = ctx.getSystemService(NotificationManager::class.java) ?: return
        mgr.cancel(ID)
        mgr.createNotificationChannel(NotificationChannel(CHANNEL, "Subscription", NotificationManager.IMPORTANCE_HIGH))
        val until = runCatching { java.time.format.DateTimeFormatter.ofPattern("dd MMM yyyy").withZone(java.time.ZoneId.systemDefault())
            .format(java.time.Instant.parse(a.expiresAt)) }.getOrDefault("")
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_notification)
            .setContentTitle("${com.wareejiye.system.Brand.name}: payment received ✓")
            .setContentText("Subscription active until $until — thank you")
            .setPriority(NotificationCompat.PRIORITY_HIGH).setAutoCancel(true).build()
        runCatching { mgr.notify(ID + 1, n) }

    }
}
