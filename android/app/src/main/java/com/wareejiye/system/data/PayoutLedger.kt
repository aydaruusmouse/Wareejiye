package com.wareejiye.system.data

import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Payout ledger + double-send flag.
 *
 * [sweep] loops the SMS from [WINDOW_START] onward for ZAAD "… ayaad u dirtay …" payout confirmations
 * and records one row per Tix in `payout_ledger`. It links each payout to the exchange order that
 * carries its Tix ([TransactionEntity.payout_ref]) and flags a double send — the same recipient paid
 * the same amount in the same currency under two or more different Tix — on the ledger and, once, on
 * every matched order (which then syncs to the portal through `activity_json`).
 *
 * This only records and flags; the money block lives in ExchangeEngine's pre-dial guard (keyed on the
 * incoming payment's Tix), independent of this sweep.
 */
object PayoutLedger {
    private const val TAG = "WareejiyePayout"
    /**
     * Sweep from the start of 18 Dec 2026 (local) onward, so 18 and 19 Dec are covered in full (the
     * days of khadar's losses) along with every day after. Change this date to move the window.
     */
    private val WINDOW_START: Instant = LocalDate.of(2026, 12, 18).atStartOfDay(ZoneId.systemDefault()).toInstant()
    /** Ledger rows are kept this long for review. */
    private const val RETAIN_DAYS = 30L

    // Mirrors ExchangeEngine.SENT_SMS — the "money sent" confirmation ZAAD returns.
    private val SENT_SMS = Regex(
        """Tix\s*:?\s*(\d+)\s*,?\s*(\$|SLSH|SLS|SH)?\s*([\d][\d,]*(?:\.\d+)?)\s*(?:SLSH|SLS)?\s*ayaad\s+u\s+dirtay[^(]*\(\s*(\+?\d{6,})\s*\)""",
        RegexOption.IGNORE_CASE
    )

    fun round2(a: Double) = Math.round(a * 100.0) / 100.0
    private fun groupKey(recipient: String, amount: Double, currency: String) = "$recipient|${round2(amount)}|$currency"

    private class Parsed(val tix: String, val recipient: String, val amount: Double, val currency: String)

    /** Parse one payout SMS; falls back to the sender short code (898→USD, 222→SLSH) when the body omits the symbol. */
    private fun parse(sms: SmsMessageEntity): Parsed? {
        val m = SENT_SMS.find(sms.body) ?: return null
        val tix = m.groupValues[1]
        if (tix.isBlank()) return null
        val cur = when {
            m.groupValues[2].contains("$") -> "USD"
            m.groupValues[2].isNotBlank() -> "SLSH"
            else -> when (sms.phone.filter { it.isDigit() }) { "898" -> "USD"; "222" -> "SLSH"; else -> return null }
        }
        val amt = m.groupValues[3].replace(",", "").toDoubleOrNull() ?: return null
        val to = m.groupValues[4].filter { it.isDigit() }.takeLast(9)
        if (to.length < 9) return null
        return Parsed(tix, to, amt, cur)
    }

    /**
     * Records payouts from [WINDOW_START] onward and re-flags doubles. Idempotent and cheap to call
     * often; each Tix is stored once. Returns how many payouts are currently flagged as possible doubles.
     */
    suspend fun sweep(db: HageRoomDatabase, skipSlsh: Boolean = false): Int {
        val now = Instant.now()
        val since = WINDOW_START
        // Orders that already carry a ZAAD Tix in payout_ref → the payout they settled.
        val tixToOrder = db.transactionDao().getAll()
            .mapNotNull { o -> o.payout_ref?.takeIf { it.isNotBlank() && it.all(Char::isDigit) }?.let { it to o.id } }
            .toMap()

        // 1) Record every payout SMS inside the window.
        for (sms in db.smsDao().getAll()) {   // newest first
            if (runCatching { Instant.parse(sms.timestamp).isBefore(since) }.getOrDefault(false)) break
            val p = parse(sms) ?: continue
            if (skipSlsh && p.currency == "SLSH") continue   // the merchant report owns shilling payouts
            db.payoutLedgerDao().insertIfNew(
                PayoutLedgerEntity(
                    tix = p.tix, recipient = p.recipient, amount = p.amount, currency = p.currency,
                    sent_at = sms.timestamp, sms_id = sms.id, order_id = tixToOrder[p.tix], created_at = now.toString()
                )
            )
            // An order may claim its Tix after the row was first stored — keep the link fresh.
            tixToOrder[p.tix]?.let { db.payoutLedgerDao().linkOrder(p.tix, it) }
        }

        // 2) Flag doubles: same recipient + amount + currency under 2+ distinct Tix within the window.
        var flagged = 0
        db.payoutLedgerDao().getSince(since.toString())
            .filter { !(skipSlsh && it.currency == "SLSH") }   // report owns SLSH doubles when configured
            .groupBy { groupKey(it.recipient, it.amount, it.currency) }
            .values.forEach { group ->
                val distinct = group.distinctBy { it.tix }
                val isDouble = distinct.size >= 2
                distinct.forEach { e -> if (e.is_double != isDouble) db.payoutLedgerDao().setDouble(e.tix, isDouble) }
                if (isDouble) {
                    flagged += distinct.size
                    val tixList = distinct.sortedBy { it.sent_at }.joinToString(", ") { it.tix }
                    distinct.mapNotNull { it.order_id }.distinct().forEach { orderId ->
                        warnOrder(db, orderId, distinct.first(), distinct.size, tixList)
                    }
                }
            }
        if (flagged > 0) Log.w(TAG, "Payout ledger: $flagged payouts flagged as possible doubles since $WINDOW_START")

        // Trim rows past the retention window so the table stays small.
        runCatching { db.payoutLedgerDao().deleteOlderThan(now.minusSeconds(RETAIN_DAYS * 24 * 3600).toString()) }
        return flagged
    }

    /** True when this exact payout (recipient + amount + currency) already sits in the ledger under a
     *  different Tix than [exceptTix], within the given window — the signal the pre-dial guard reads. */
    suspend fun alreadySent(db: HageRoomDatabase, recipient: String, amount: Double, currency: String,
                            windowSeconds: Long, exceptTix: String? = null): PayoutLedgerEntity? {
        val to = recipient.filter { it.isDigit() }.takeLast(9)
        if (to.length < 9) return null
        val since = Instant.now().minusSeconds(windowSeconds).toString()
        return db.payoutLedgerDao().getSince(since).firstOrNull {
            it.recipient == to && it.currency == currency &&
                kotlin.math.abs(it.amount - amount) < 0.005 && it.tix != exceptTix
        }
    }

    /** One-time "possible double payout" note on a matched order; it reaches the portal via activity_json. */
    private suspend fun warnOrder(db: HageRoomDatabase, orderId: String, sample: PayoutLedgerEntity, count: Int, tixList: String) {
        val tx = db.transactionDao().getById(orderId) ?: return
        val marker = "\u26A0 Possible double payout"
        if (tx.activity_json.contains(marker)) return   // already warned
        val msg = "$marker: ${Exchange.money(sample.amount, sample.currency)} to ${sample.recipient} sent " +
            "$count times (Tix $tixList). Check ZAAD — one may be a duplicate."
        val arr = JSONArray(tx.activity_json).put(JSONObject().apply {
            put("id", java.util.UUID.randomUUID().toString())
            put("timestamp", Instant.now().toString())
            put("message", msg)
            put("type", "system")
        })
        db.transactionDao().upsert(tx.copy(activity_json = arr.toString()))
    }
}
