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

    /** Fills {name} {wallet} {phone} {recharge} {package} (any letter case). Missing name → blank, extra spaces tidied. */
    fun fill(text: String, c: CustomerEntity?): String {
        val values = mapOf(
            "name" to (c?.name?.trim().orEmpty()),
            "wallet" to ("SLSH " + "%,.0f".format(c?.balance ?: 0.0)),
            "phone" to (c?.phone.orEmpty()),
            "recharge" to (c?.recharge_number.orEmpty()),
            "package" to (c?.preferred_service.orEmpty()),
        )
        return Regex("""\{\s*(\w+)\s*\}""").replace(text) { m -> values[m.groupValues[1].lowercase()] ?: m.value }
            .replace(Regex("[ \t]{2,}"), " ").replace(Regex(" ([,.!?])"), "$1").trim()
    }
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
        else -> if (kind.startsWith("group")) "Group SMS" to "Scheduled" else "Sent" to "Blocked"
    }

    /** Group kind for one campaign: "group|<campaign id>". */
    fun groupKind(campaignId: String) = "group|$campaignId"

    /** Delivery status → label + colour status. */
    fun statusLabel(direction: String): Pair<String, String> = when (direction) {
        "outbound-delivered" -> "Delivered" to "Successful"
        "outbound" -> "Sent" to "Processing"
        "outbound-failed" -> "Failed" to "Unsuccessful"
        else -> "Sending…" to "Pending"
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
    /** Sends again every automatic message that failed (new record each; the failed one is removed). */
    suspend fun resendFailedAuto(ctx: Context, db: HageRoomDatabase): Int {
        val failed = db.smsDao().getAll().filter { it.direction == "outbound-failed" && it.sim_type.startsWith("auto_") }
        val telesom = db.simRouteDao().getAll().firstOrNull { it.enabled && it.network.equals("Telesom", ignoreCase = true) }
        failed.forEach { m ->
            if (send(ctx, db, m.phone, m.body, simId = telesom?.id, kind = m.sim_type)) db.smsDao().delete(m.id)
        }
        return failed.size
    }

    suspend fun auto(ctx: Context, db: HageRoomDatabase, key: String, phone: String, text: String) {
        if (!enabled(ctx, key) || phone.isBlank()) return
        // Automatic messages go out from the Telesom wallet SIM to the customer's sender number.
        val telesom = db.simRouteDao().getAll().firstOrNull { it.enabled && it.network.equals("Telesom", ignoreCase = true) }
        runCatching { send(ctx, db, phone, text, simId = telesom?.id, kind = key) }.onFailure { Log.w(TAG, "Auto SMS failed: ${it.message}") }
    }

    /** Sends one SMS (split into parts if long) from [simId] or the Settings SIM; returns true when handed to Android. */
    suspend fun send(ctx: Context, db: HageRoomDatabase, phoneIn: String, text: String, simId: String?, kind: String = "manual"): Boolean {
        val phone = Phones.local(phoneIn)   // always 0634411977 format
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
            Log.w(TAG, "No SEND_SMS permission"); return false
        }
        val routes = db.simRouteDao().getAll().filter { it.enabled }
        // Chosen SIM, else the bundle SIM (Somtel) — the Telesom wallet SIM is only a fallback.
        val route = routes.firstOrNull { it.id == (simId ?: senderSimId(ctx)) }
            ?: routes.firstOrNull { !it.network.equals("Telesom", ignoreCase = true) } ?: routes.firstOrNull()
        @Suppress("DEPRECATION")
        val manager: SmsManager = when {
            route != null && route.subscription_id >= 0 && Build.VERSION.SDK_INT >= 31 ->
                ctx.getSystemService(SmsManager::class.java).createForSubscriptionId(route.subscription_id)
            route != null && route.subscription_id >= 0 -> SmsManager.getSmsManagerForSubscriptionId(route.subscription_id)
            Build.VERSION.SDK_INT >= 31 -> ctx.getSystemService(SmsManager::class.java)
            else -> SmsManager.getDefault()
        }
        val msgId = UUID.randomUUID().toString()
        // Saved first as "outbound-pending"; Android's sent / delivered reports update it (see SmsReport).
        db.smsDao().insert(
            SmsMessageEntity(
                id = msgId, phone = phone, body = text, direction = "outbound-pending", sim_type = kind,
                timestamp = Instant.now().toString(), processed = true
            )
        )
        // Somtel rejects joined (multipart) SMS, so long text goes out as separate single SMS:
        // one per line (Somali / English), and any line still too long is cut into single-SMS pieces.
        val parts = ArrayList(text.lines().map { it.trim() }.filter { it.isNotEmpty() }.flatMap { manager.divideMessage(it) })
        if (parts.isEmpty()) parts.add(text)
        fun pi(action: String, i: Int) = android.app.PendingIntent.getBroadcast(
            ctx, (msgId.hashCode() * 31 + i) * 2 + (if (action == SmsReport.SENT) 0 else 1),
            android.content.Intent(action).setPackage(ctx.packageName).putExtra("id", msgId).putExtra("last", i == parts.size - 1),
            android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
        val sent = ArrayList(parts.indices.map { pi(SmsReport.SENT, it) })
        val delivered = ArrayList(parts.indices.map { pi(SmsReport.DELIVERED, it) })
        val ok = runCatching { parts.indices.forEach { manager.sendTextMessage(phone, null, parts[it], sent[it], delivered[it]) } }
            .onFailure { Log.w(TAG, "Send to $phone failed: ${it.message}") }.isSuccess
        if (!ok) db.smsDao().setDirection(msgId, "outbound-failed")
        Log.i(TAG, "SMS to $phone via ${route?.sim_no ?: "default SIM"}: ${if (ok) "sent" else "FAILED"}")
        return ok
    }
}
