package com.wareejiye.system.data.merchant

import android.util.Log
import com.wareejiye.system.data.Exchange
import com.wareejiye.system.data.HageRoomDatabase
import com.wareejiye.system.data.PayoutLedgerEntity
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

/**
 * Shilling payout ledger built from the Telesom merchant Activity Report instead of the ZAAD SMS.
 *
 * The SMS ledger ([com.wareejiye.system.data.PayoutLedger]) only parses "… ayaad u dirtay …" texts,
 * so payouts sent FROM a merchant account (which confirm in a different wording) never entered it and
 * their doubles went unseen. The report lists every payout as a DEBIT row, so this catches them all.
 *
 * Responsibility split: this records payouts and flags doubles / returns for review (the same role
 * PayoutLedger plays for USD). The status flip Processing → Transferred is done by the engine
 * (ExchangeEngine.confirmOutFromReport), which reuses its own held-order and auto-reply handling.
 *
 * Rows are stored in the shared `payout_ledger` table keyed by the report's TRANSFERID. [SOURCE] marks
 * them so they are distinguishable from SMS rows.
 */
object MerchantLedger {
    private const val TAG = "WareejiyeMerchant"
    const val SOURCE = "report"
    private const val RETAIN_DAYS = 30L
    private val WARN = "\u26A0 Possible double payout"
    private val BACK = "\u21A9 Payout returned"

    private fun round2(a: Double) = Math.round(a * 100.0) / 100.0
    private fun groupKey(recipient: String, amount: Double) = "$recipient|${round2(amount)}"

    /**
     * Records the DEBIT (out) rows from [rows] as shilling payouts, re-flags doubles, and notes returns
     * (a CREDIT that reverses a prior DEBIT). Idempotent: each TRANSFERID is stored once. Returns how
     * many payouts are currently flagged as possible doubles.
     */
    suspend fun record(db: HageRoomDatabase, rows: List<BackendMerchant.Row>): Int {
        val now = Instant.now()
        // Orders that already carry a TRANSFERID in payout_ref → the payout they settled.
        val tixToOrder = db.transactionDao().getAll()
            .mapNotNull { o -> o.payout_ref?.takeIf { it.isNotBlank() && it.all(Char::isDigit) }?.let { it to o.id } }
            .toMap()

        var earliest = now
        for (r in rows.filter { it.debit > 0.0 && it.recipient.length >= 5 }) {
            runCatching { Instant.parse(r.at) }.getOrNull()?.let { if (it.isBefore(earliest)) earliest = it }
            db.payoutLedgerDao().insertIfNew(
                PayoutLedgerEntity(
                    tix = r.tix, recipient = r.recipient, amount = round2(r.debit), currency = "SLSH",
                    sent_at = r.at, sms_id = SOURCE, order_id = tixToOrder[r.tix], created_at = now.toString()
                )
            )
            tixToOrder[r.tix]?.let { db.payoutLedgerDao().linkOrder(r.tix, it) }
        }

        // Flag doubles among report rows: same recipient + amount under 2+ TRANSFERIDs in the window.
        val since = earliest.minusSeconds(60).toString()
        var flagged = 0
        db.payoutLedgerDao().getSince(since)
            .filter { it.currency == "SLSH" && it.sms_id == SOURCE }
            .groupBy { groupKey(it.recipient, it.amount) }
            .values.forEach { group ->
                val distinct = group.distinctBy { it.tix }
                val isDouble = distinct.size >= 2
                distinct.forEach { e -> if (e.is_double != isDouble) db.payoutLedgerDao().setDouble(e.tix, isDouble) }
                if (isDouble) {
                    flagged += distinct.size
                    val tixList = distinct.sortedBy { it.sent_at }.joinToString(", ") { it.tix }
                    distinct.mapNotNull { it.order_id }.distinct().forEach { orderId ->
                        note(db, orderId, WARN, "$WARN: ${Exchange.money(distinct.first().amount, "SLSH")} to " +
                            "${distinct.first().recipient} sent ${distinct.size} times (Tix $tixList). Check ZAAD — one may be a duplicate.")
                    }
                }
            }

        // Returns: a CREDIT whose recipient + amount matches a payout we sent today → it came back.
        val debitsByKey = rows.filter { it.debit > 0.0 }.associateBy { groupKey(it.recipient, round2(it.debit)) }
        for (c in rows.filter { it.credit > 0.0 && it.recipient.length >= 5 }) {
            val match = debitsByKey[groupKey(c.recipient, round2(c.credit))] ?: continue
            tixToOrder[match.tix]?.let { orderId ->
                note(db, orderId, "$BACK ${c.tix}", "$BACK: ${Exchange.money(c.credit, "SLSH")} from ${c.counterparty.ifBlank { c.recipient }} " +
                    "came back (Tix ${c.tix}) — a double-send looks recovered.")
            }
        }

        if (flagged > 0) Log.w(TAG, "Report ledger: $flagged shilling payouts flagged as possible doubles")
        runCatching { db.payoutLedgerDao().deleteOlderThan(now.minusSeconds(RETAIN_DAYS * 24 * 3600).toString()) }
        return flagged
    }

    /** One-time note on an order (deduped by [marker]); reaches the portal via activity_json. */
    private suspend fun note(db: HageRoomDatabase, orderId: String, marker: String, msg: String) {
        val tx = db.transactionDao().getById(orderId) ?: return
        if (tx.activity_json.contains(marker)) return
        val arr = JSONArray(tx.activity_json).put(JSONObject().apply {
            put("id", java.util.UUID.randomUUID().toString())
            put("timestamp", Instant.now().toString())
            put("message", msg)
            put("type", "system")
        })
        db.transactionDao().upsert(tx.copy(activity_json = arr.toString()))
    }
}
