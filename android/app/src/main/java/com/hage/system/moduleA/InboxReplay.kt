package com.hage.system.moduleA

import android.content.Context
import android.provider.Telephony
import android.util.Log
import com.hage.system.data.HageRoomDatabase
import com.hage.system.data.SeedData
import com.hage.system.data.SmsMessageEntity
import java.time.Instant

/**
 * Single entry point for incoming SMS (live broadcast or inbox replay after downtime).
 * SMS on a subscription mapped to a SIM route is Provider B (balance updates); everything else is Provider A.
 */
object InboxReplay {
    private const val TAG = "HageInboxReplay"
    private const val PREFS = "hage_module_a"
    private const val KEY_LAST_MILLIS = "last_sms_millis"

    suspend fun ingest(context: Context, db: HageRoomDatabase, from: String, body: String, millis: Long, subId: Int) {
        // Payment short codes (222 / 898) are always payments, whichever SIM receives them.
        // Admin's payment-collector phone: forward ZAAD/EVC "received money" SMS to the portal.
        if (isPaymentSender(from) && body.contains("ka heshay", ignoreCase = true)) {
            com.hage.system.data.BackendSync.forwardPaymentSms(context, from, body)
        }
        // Somtel service SMS (reseller balance / bundle confirmation) are handled here, not as payments.
        if (ResellerSms.handle(db, from, body, subId)) {
            markSeen(context, millis)
            return
        }
        val isProviderB = !isPaymentSender(from) && subId >= 0 &&
            db.simRouteDao().getAll().any { it.subscription_id == subId }
        val sms = SmsMessageEntity(
            id = SeedData.newId(),
            phone = from,
            body = body,
            direction = "inbound",
            sim_type = if (isProviderB) "provider_b" else "provider_a",
            timestamp = Instant.ofEpochMilli(millis).toString(),
            processed = false
        )
        db.smsDao().insert(sms)
        Log.i(TAG, "SMS from=$from sub=$subId -> ${sms.sim_type} body=\"${body.take(160)}\"")
        val reader = SmsPaymentReader(db)
        if (isProviderB) reader.processProviderBSms(sms, subId) else reader.processSms(sms)
        markSeen(context, millis)
    }

    /** Replays inbox SMS received since the last one we processed (device reboot / service downtime). */
    suspend fun replay(context: Context, db: HageRoomDatabase) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val since = prefs.getLong(KEY_LAST_MILLIS, -1L)
        if (since < 0) {
            // First run: start from now rather than importing the whole inbox.
            markSeen(context, System.currentTimeMillis())
            return
        }
        val rows = mutableListOf<Triple<String, String, Pair<Long, Int>>>()
        try {
            context.contentResolver.query(
                Telephony.Sms.Inbox.CONTENT_URI,
                arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE, Telephony.Sms.SUBSCRIPTION_ID),
                "${Telephony.Sms.DATE} > ?",
                arrayOf(since.toString()),
                "${Telephony.Sms.DATE} ASC"
            )?.use { c ->
                while (c.moveToNext()) {
                    rows += Triple(c.getString(0).orEmpty(), c.getString(1).orEmpty(), c.getLong(2) to c.getInt(3))
                }
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "READ_SMS not granted — cannot replay inbox", e)
            return
        }
        // Fingerprints in Module A drop anything already handled by the live receiver.
        rows.forEach { (from, body, meta) -> ingest(context, db, from, body, meta.first, meta.second) }
        if (rows.isNotEmpty()) Log.i(TAG, "Replayed ${rows.size} SMS since $since")
    }

    private fun markSeen(context: Context, millis: Long) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (millis > prefs.getLong(KEY_LAST_MILLIS, -1L)) prefs.edit().putLong(KEY_LAST_MILLIS, millis).apply()
    }
}
