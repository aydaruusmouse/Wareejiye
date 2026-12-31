package com.wareejiye.system.data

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
    const val AUTO_REFERRAL = "auto_referral"
    const val AUTO_BELOW_MIN = "auto_below_min"

    /** Label + colour status for a sent message's kind. */
    fun kindLabel(kind: String): Pair<String, String> = when (kind) {
        AUTO_TOPUP -> "Auto · Top-up needed" to "Pending"
        AUTO_EXTRA -> "Auto · Extra kept" to "Processing"
        AUTO_REFUND -> "Auto · Refund done" to "Successful"
        AUTO_REFERRAL -> "Auto · Referral bonus" to "Successful"
        AUTO_BELOW_MIN -> "Auto · Below minimum" to "Pending"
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

    // Plain, friendly wording — no "You sent SLSH", "ZAAD" or "Tix", which Telesom blocks as fake payment receipts.
    // Editable in Settings → Automatic SMS texts. Placeholders: {brand} {bundle} {paid} {missing} {extra} {total} {amount}.
    // {brand} is replaced with the app's brand name (app_name) at send time, so each flavour signs its own SMS.
    val DEFAULT_TEXTS: Map<String, String> get() = linkedMapOf(
        AUTO_BELOW_MIN to "{brand}: Waxaan helnay {received}. Ugu yaraan {min} ayaa la wareejin karaa; hadda waxaad haysataa {total}. " +
            "Fadlan ku dar {missing} si laguugu diro.\n" +
            "{brand}: We received {received}. The minimum transfer is {min}; your balance is {total}. Please add {missing} to receive it.",
        AUTO_TOPUP to "{brand}: Mahadsanid. {bundle} wuxuu u baahan yahay {missing} kale. Fadlan ku dar si laguugu shubo.\n" +
            "{brand}: Thank you. {bundle} needs {missing} more. Please add it to receive your bundle.",
        AUTO_EXTRA to "{brand}: {bundle} waa laguu diray. {extra} ayaa kuu hartay, wadartaada waa {total}.\n" +
            "{brand}: Your {bundle} is on its way. {extra} was saved for you, your total is {total}.",
        AUTO_REFUND to "{brand}: {amount}-kii kuu harsanaa waa laguu soo celiyay. Mahadsanid.\n" +
            "{brand}: Your saved {amount} has been returned to you. Thank you.",
        AUTO_REFERRAL to "{brand}: Mahadsanid! {friend} oo aad noo keentay ayaa adeeg qaatay. {amount} ayaa lagugu daray, wadartaada waa {total}.\n" +
            "{brand}: Thank you! {friend} whom you referred got a bundle. {amount} was added for you, your total is {total}."
    )
    fun template(ctx: Context, key: String): String =
        (prefs(ctx).getString("text_$key", null) ?: DEFAULT_TEXTS[key].orEmpty())
            .replace("{brand}", ctx.getString(com.wareejiye.system.R.string.app_name))
    fun setTemplate(ctx: Context, key: String, text: String?) =
        prefs(ctx).edit().apply { if (text.isNullOrBlank()) remove("text_$key") else putString("text_$key", text) }.apply()

    private fun render(key: String, vararg v: Pair<String, String>): String {
        var t = template(com.wareejiye.system.HageApplication.instance, key)
        v.forEach { (k, x) -> t = t.replace("{$k}", x) }
        return t
    }

    fun topupText(bundle: String, paid: Double, missing: Double) =
        render(AUTO_TOPUP, "bundle" to bundle, "paid" to n(paid), "missing" to n(missing))

    fun extraText(bundle: String, extra: Double, wallet: Double) =
        render(AUTO_EXTRA, "bundle" to bundle, "extra" to n(extra), "total" to n(wallet))

    fun referralText(friend: String, amount: Double, total: Double) =
        render(AUTO_REFERRAL, "friend" to friend, "amount" to n(amount), "total" to n(total))

    @Suppress("UNUSED_PARAMETER")
    /** Below the minimum: values are already formatted with their currency (e.g. "SLSH 30,000"). */
    fun belowMinText(received: String, min: String, total: String, missing: String) =
        render(AUTO_BELOW_MIN, "received" to received, "min" to min, "total" to total, "missing" to missing)

    fun refundText(amount: Double, tix: String?) = render(AUTO_REFUND, "amount" to n(amount))

    /** Automatic message, if that type is switched on. Never throws. */
    /** 634411977 / 252634411977 → 0634411977; other numbers unchanged. Storage and USSD keep their own format. */
    fun withZero(p: String): String {
        val d = p.filter { it.isDigit() }
        return when {
            d.length == 9 && d[0] != '0' -> "0$d"
            d.length == 12 && d.startsWith("252") -> "0" + d.substring(3)
            else -> p.trim()
        }
    }

    suspend fun auto(ctx: Context, db: HageRoomDatabase, key: String, phone: String, text: String) {
        if (!enabled(ctx, key) || phone.isBlank()) return
        // Automatic messages go out from the Telesom wallet SIM to the customer's sender number.
        val telesom = db.simRouteDao().getAll().firstOrNull { it.enabled && it.network.equals("Telesom", ignoreCase = true) }
        // Customer number with a leading 0 (0634411977), same as group SMS.
        val d = phone.filter { it.isDigit() }
        val to = if (d.length == 9 && d[0] != '0') "0$d" else phone
        if (telesom == null) { Log.w(TAG, "Auto SMS skipped: no enabled Telesom SIM"); return }
        runCatching { send(ctx, db, to, text, simId = telesom.id, kind = key) }.onFailure { Log.w(TAG, "Auto SMS failed: ${it.message}") }
    }

    /** Sends one SMS (split into parts if long) from [simId] or the Settings SIM; returns true when handed to Android. */
    suspend fun send(ctx: Context, db: HageRoomDatabase, phoneIn: String, text: String, simId: String?, kind: String = "manual"): Boolean {
        // Every SMS (automatic, group, manual) goes to the number with a leading 0: 634411977 → 0634411977.
        val phone = withZero(phoneIn)
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
            Log.w(TAG, "No SEND_SMS permission"); return false
        }
        val routes = db.simRouteDao().getAll().filter { it.enabled && Exchange.usable(it.network) }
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
