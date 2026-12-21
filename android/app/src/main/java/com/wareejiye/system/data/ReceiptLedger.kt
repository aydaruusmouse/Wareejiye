package com.wareejiye.system.data

import android.util.Log
import com.wareejiye.system.moduleA.Currency
import com.wareejiye.system.moduleA.SmsPaymentParser
import com.wareejiye.system.moduleA.isPaymentSender
import java.time.Instant

/**
 * Receipt ledger: one row per incoming payment SMS ("… ka heshay …" / EVC dollar received).
 *
 * [sweep] reads the SMS that arrived since the last sweep, records every payment received (by its own Tix),
 * and links each to the exchange order it created — backfilling the order's pay-in Tix when an older app
 * version never stored it. It never creates an order and never sends money; it only reads and records.
 *
 * Paired with [PayoutLedger], it lets the portal count a customer's payments IN against their payouts
 * OUT: shilling paid out more times than dollars were received is the double-send loss.
 */
object ReceiptLedger {
    private const val TAG = "WareejiyeReceipt"
    /** Reads only the SMS since the last sweep ([LedgerCursor]); rows kept [LedgerCursor.KEEP_DAYS] days. */
    private const val CURSOR = "receipt"

    private val SENT_MARKER = Regex("""ayaad\s+u\s+dirtay|\bu\s+dirtay\b""", RegexOption.IGNORE_CASE)
    private val RECEIVED_MARKER = Regex("""ka\s*heshay|Received\s+from|Lacagta\s*:""", RegexOption.IGNORE_CASE)

    private fun within(aIso: String, b: Instant, minutes: Long): Boolean = runCatching {
        kotlin.math.abs(java.time.Duration.between(Instant.parse(aIso), b).toMinutes()) <= minutes
    }.getOrDefault(false)

    /** Records receipts and links them to orders. Idempotent and cheap to call often. */
    suspend fun sweep(db: HageRoomDatabase) {
        val now = Instant.now()
        val since = LedgerCursor.keepSince(now)

        // 1) Record every incoming payment SMS inside the window (one row per payment ref).
        val fresh = db.smsDao().getSince(LedgerCursor.scanFrom(CURSOR, now))   // only what arrived since the last sweep
        for (sms in fresh) {   // newest first
            if (!isPaymentSender(sms.phone)) continue
            if (SENT_MARKER.containsMatchIn(sms.body)) continue        // a payout, not a receipt
            if (!RECEIVED_MARKER.containsMatchIn(sms.body)) continue   // not a received-money SMS
            val p = SmsPaymentParser.parse(sms.body)
            val sender = p.senderNumber.filter { it.isDigit() }.takeLast(9)
            if (sender.length < 9 || p.amount <= 0) continue
            val currency = Currency.ofChannel(sms.phone) ?: p.currency
            val ref = SmsPaymentParser.fingerprint(sender, p.amount, p.transactionId, sms.timestamp)
            db.receiptLedgerDao().insertIfNew(
                ReceiptLedgerEntity(
                    ref = ref, tix = p.transactionId.orEmpty(), sender = sender, amount = p.amount,
                    currency = currency, received_at = sms.timestamp, sms_id = sms.id,
                    order_id = null, created_at = now.toString()
                )
            )
        }

        // 2) Link receipts to exchange orders, and backfill the pay-in Tix an older app never stored.
        // Only recent orders: an older one has no receipt left in the ledger to link to.
        val orders = db.transactionDao().getAll().filter { it.service == SERVICE_EXCHANGE && it.created_at >= since.toString() }
        val receipts = db.receiptLedgerDao().getSince(since.toString())
        val byRef = receipts.associateBy { it.ref }
        val claimed = HashSet<String>()
        // 2a) Orders that already carry their payment's ref (new orders): link straight through.
        for (o in orders) {
            val fp = o.sms_fingerprint
            if (!fp.isNullOrBlank()) byRef[fp]?.let { r ->
                if (r.order_id != o.id) db.receiptLedgerDao().linkOrder(fp, o.id)
                claimed.add(fp)
            }
        }
        // 2b) Old orders with no usable ref: match a free receipt by number + amount + time, backfill its Tix.
        for (o in orders) {
            val fp = o.sms_fingerprint
            if (!fp.isNullOrBlank() && byRef[fp] != null) continue   // handled in 2a
            val sender9 = o.sender.filter { it.isDigit() }.takeLast(9)
            val oAt = runCatching { Instant.parse(o.created_at) }.getOrNull()
            val match = receipts.firstOrNull { r ->
                r.ref !in claimed && r.order_id == null && r.sender == sender9 &&
                    r.currency == o.currency && kotlin.math.abs(r.amount - o.price) < 0.01 &&
                    (oAt == null || within(r.received_at, oAt, 30))
            } ?: continue
            db.receiptLedgerDao().linkOrder(match.ref, o.id)
            claimed.add(match.ref)
            if (match.tix.isNotBlank() && (fp.isNullOrBlank() || fp.startsWith("sha:"))) {
                db.transactionDao().upsert(o.copy(sms_fingerprint = "txn:${match.tix}"))
            }
        }

        runCatching { db.receiptLedgerDao().deleteOlderThan(since.toString()) }
        LedgerCursor.save(CURSOR, fresh.firstOrNull()?.timestamp)
        Log.i(TAG, "Receipt ledger: ${fresh.size} new SMS read, ${receipts.size} receipts in the last ${LedgerCursor.KEEP_DAYS} days")
    }
}
