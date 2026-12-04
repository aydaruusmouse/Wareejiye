package com.hage.system.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.SmsManager
import android.util.Log
import androidx.core.content.ContextCompat
import java.time.Instant
import java.util.UUID

/**
 * Outgoing SMS to customers, from the SIM chosen in Settings (Somtel or Telesom).
 * Automatic messages (each can be turned off): top-up needed, extra kept, refund done.
 * Every message is Somali + English. Sent messages are logged in the SMS screen (direction "outbound").
 */
object SmsOut {
    private const val TAG = "HageSmsOut"
    private const val PREFS = "hage_sms_out"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun senderSimId(ctx: Context): String = prefs(ctx).getString("sim_id", "").orEmpty()
    fun setSenderSimId(ctx: Context, id: String) = prefs(ctx).edit().putString("sim_id", id).apply()
    fun enabled(ctx: Context, key: String): Boolean = prefs(ctx).getBoolean(key, true)
    fun setEnabled(ctx: Context, key: String, on: Boolean) = prefs(ctx).edit().putBoolean(key, on).apply()

    const val AUTO_TOPUP = "auto_topup"
    const val AUTO_EXTRA = "auto_extra"
    const val AUTO_REFUND = "auto_refund"

    /** Label + colour status for a sent message's kind. */
    fun kindLabel(kind: String): Pair<String, String> = when (kind) {
        AUTO_TOPUP -> "Auto · Top-up needed" to "Pending"
        AUTO_EXTRA -> "Auto · Extra kept" to "Processing"
        AUTO_REFUND -> "Auto · Refund done" to "Successful"
        "group" -> "Group SMS" to "Scheduled"
        else -> "Sent" to "Blocked"
    }

    private fun n(v: Double) = "%,.0f".format(v)

    fun topupText(bundle: String, paid: Double, missing: Double) =
        "Waxaad soo dirtay SLSH ${n(paid)}. $bundle waa in aad soo dirtaa SLSH ${n(missing)} oo dheeraad ah si laguugu shubo.\n" +
            "You sent SLSH ${n(paid)}. Please send SLSH ${n(missing)} more to get $bundle."

    fun extraText(bundle: String, extra: Double, wallet: Double) =
        "$bundle waa lagu shubay. SLSH ${n(extra)} oo dheeraad ah ayaa kuu kaydsan (wadarta: SLSH ${n(wallet)}).\n" +
            "$bundle sent. Extra SLSH ${n(extra)} is kept in your wallet (total SLSH ${n(wallet)})."

    fun refundText(amount: Double, tix: String?) =
        "SLSH ${n(amount)} oo dheeraad ahaa waxaa lagugu celiyay ZAAD" + (tix?.let { " (Tix $it)" } ?: "") + ".\n" +
            "Your extra SLSH ${n(amount)} has been refunded by ZAAD" + (tix?.let { " (Tix $it)" } ?: "") + "."

    /** Automatic message, if that type is switched on. Never throws. */
    suspend fun auto(ctx: Context, db: HageRoomDatabase, key: String, phone: String, text: String) {
        if (!enabled(ctx, key) || phone.isBlank()) return
        runCatching { send(ctx, db, phone, text, simId = null, kind = key) }.onFailure { Log.w(TAG, "Auto SMS failed: ${it.message}") }
    }

    /** Sends one SMS (split into parts if long) from [simId] or the Settings SIM; returns true when handed to Android. */
    suspend fun send(ctx: Context, db: HageRoomDatabase, phone: String, text: String, simId: String?, kind: String = "manual"): Boolean {
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
            Log.w(TAG, "No SEND_SMS permission"); return false
        }
        val routes = db.simRouteDao().getAll().filter { it.enabled }
        val route = routes.firstOrNull { it.id == (simId ?: senderSimId(ctx)) } ?: routes.firstOrNull()
        @Suppress("DEPRECATION")
        val manager: SmsManager = when {
            route != null && route.subscription_id >= 0 && Build.VERSION.SDK_INT >= 31 ->
                ctx.getSystemService(SmsManager::class.java).createForSubscriptionId(route.subscription_id)
            route != null && route.subscription_id >= 0 -> SmsManager.getSmsManagerForSubscriptionId(route.subscription_id)
            Build.VERSION.SDK_INT >= 31 -> ctx.getSystemService(SmsManager::class.java)
            else -> SmsManager.getDefault()
        }
        val ok = runCatching { manager.sendMultipartTextMessage(phone, null, manager.divideMessage(text), null, null) }
            .onFailure { Log.w(TAG, "Send to $phone failed: ${it.message}") }.isSuccess
        db.smsDao().insert(
            SmsMessageEntity(
                id = UUID.randomUUID().toString(), phone = phone, body = text,
                direction = if (ok) "outbound" else "outbound-failed", sim_type = kind,
                timestamp = Instant.now().toString(), processed = true
            )
        )
        Log.i(TAG, "SMS to $phone via ${route?.sim_no ?: "default SIM"}: ${if (ok) "sent" else "FAILED"}")
        return ok
    }
}
