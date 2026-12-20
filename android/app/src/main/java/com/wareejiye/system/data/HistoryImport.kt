package com.wareejiye.system.data

import android.content.Context
import android.provider.Telephony
import android.util.Log
import com.wareejiye.system.moduleA.isPaymentSender
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * One-time, analysis-only import of this phone's own payment SMS history from [WINDOW_START] onward.
 *
 * It reads the device inbox for the payment short codes (222 / 898) and stores any message not already
 * saved into `sms_messages` ALREADY MARKED PROCESSED. That is the whole point: a processed row is never
 * picked up by the order pipeline ([SmsPaymentReader.processSms] / `pollUnprocessed`), so importing the
 * past can never re-dial USSD or pay a customer again. The rows exist only so [PayoutLedger] and
 * [ReceiptLedger] can rebuild 18/19 Dec, surface the lost double-sends, and fill in old orders' pay-in Tix.
 */
object HistoryImport {
    private const val TAG = "WareejiyeHistory"
    private const val PREFS = "wareejiye_history"
    private const val KEY_DONE = "imported_since_18dec_v1"
    private val WINDOW_START: Instant = LocalDate.of(2026, 12, 18).atStartOfDay(ZoneId.systemDefault()).toInstant()

    /** Runs the import once (gated by a flag); safe to call every loop. */
    suspend fun runOnce(context: Context, db: HageRoomDatabase) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_DONE, false)) return
        val n = runCatching { importHistory(context, db) }.getOrElse {
            Log.e(TAG, "History import failed — will retry next run", it); return
        }
        prefs.edit().putBoolean(KEY_DONE, true).apply()
        Log.i(TAG, "History import: stored $n past payment SMS (analysis-only) since $WINDOW_START")
    }

    private suspend fun importHistory(context: Context, db: HageRoomDatabase): Int {
        val sinceMs = WINDOW_START.toEpochMilli()
        val rows = mutableListOf<Triple<String, String, Long>>()
        try {
            context.contentResolver.query(
                Telephony.Sms.Inbox.CONTENT_URI,
                arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE),
                "${Telephony.Sms.DATE} >= ?",
                arrayOf(sinceMs.toString()),
                "${Telephony.Sms.DATE} ASC"
            )?.use { c ->
                while (c.moveToNext()) {
                    val from = c.getString(0).orEmpty()
                    if (!isPaymentSender(from)) continue
                    rows += Triple(from, c.getString(1).orEmpty(), c.getLong(2))
                }
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "READ_SMS not granted — cannot import history", e)
            throw e
        }
        if (rows.isEmpty()) return 0
        // Skip any SMS already stored (same sender + text), so this never duplicates live-captured messages.
        val seen = db.smsDao().getAll().map { it.phone.filter(Char::isDigit) + "|" + it.body }.toHashSet()
        var n = 0
        for ((from, body, millis) in rows) {
            if (from.filter(Char::isDigit) + "|" + body in seen) continue
            db.smsDao().insert(
                SmsMessageEntity(
                    id = SeedData.newId(),
                    phone = from,
                    body = body,
                    direction = "inbound",
                    sim_type = "provider_a",
                    timestamp = Instant.ofEpochMilli(millis).toString(),
                    processed = true   // analysis-only: the order/payment pipeline must never touch it
                )
            )
            n++
        }
        return n
    }
}
