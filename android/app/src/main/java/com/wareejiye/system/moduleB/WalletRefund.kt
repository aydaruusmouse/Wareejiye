package com.wareejiye.system.moduleB

import android.content.Context
import android.util.Log
import com.wareejiye.system.data.HageRoomDatabase
import com.wareejiye.system.ussd.SendMoneyUssdInteractive
import com.wareejiye.system.ussd.UssdExecutor
import com.wareejiye.system.ussd.UssdResult
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Refunds a customer's wallet with ZAAD from the Telesom SIM (the SIM that receives customer payments):
 *   step 1  dial *220*{customer phone}*{amount}#
 *   step 2  answer the PIN prompt with that SIM's PIN
 * The wallet is set to 0 only when ZAAD confirms the transfer.
 */
object WalletRefund {
    private const val TAG = "HageRefund"
    const val TELESOM = "Telesom"

    private val SUCCESS = listOf("u dirtay", "u wareejisay", "waxaad dirtay", "la diray", "success", "guul", "sent")
    private val FAILURE = listOf("khalad", "ma haysid", "kuma filna", "ku filna", "failed", "incorrect", "invalid", "error", "ma guulaysan", "lama")

    data class Result(val ok: Boolean, val message: String)

    /** Written on each order whose extra was refunded; order details look for it. */
    const val REFUND_MARK = "Extra refunded"

    suspend fun refund(context: Context, db: HageRoomDatabase, customerPhone: String): Result {
        val customer = db.customerDao().getByPhone(customerPhone) ?: return Result(false, "Customer not found")
        val amount = customer.balance
        if (amount <= 0) return Result(false, "Wallet is empty")
        val route = db.simRouteDao().getAll().firstOrNull { it.enabled && it.network.equals(TELESOM, true) }
            ?: return Result(false, "No Telesom SIM — set 'SIM phone: Telesom' on the SIM that receives payments")
        val pin = com.wareejiye.system.data.SimPins.forRoute(context, route)
        if (pin.isBlank()) return Result(false, "Set the Money PIN in Settings → Security first")

        val phone = customer.phone.filter { it.isDigit() }
        val code = "*220*$phone*${"%.0f".format(amount)}#"
        Log.i(TAG, "Refund ${"%.0f".format(amount)} to $phone via SIM ${route.sim_no}")
        val results = com.wareejiye.system.data.DialLock.during("Sending refund…", "${"%,.0f".format(amount)} → $phone") {
            SendMoneyUssdInteractive.dialThenReply(context, UssdExecutor(context, route.subscription_id), code, pin)
        }

        val text = results.filterIsInstance<UssdResult.Message>().joinToString("\n") { it.text }
        val failed = results.filterIsInstance<UssdResult.Failure>().firstOrNull()
        Log.i(TAG, "Refund reply: ${text.take(200)}")
        if (failed != null) return Result(false, (failed.message ?: "").ifBlank { "USSD failed (code ${failed.code})" })
        val ok = SUCCESS.any { text.contains(it, true) } && FAILURE.none { text.contains(it, true) }
        if (!ok) return Result(false, text.ifBlank { "No confirmation from ZAAD" }.take(160))

        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
        val tix = Regex("""Tix:\s*(\d+)""").find(text)?.groupValues?.get(1)
        // Orders whose extra went into this wallet and were not refunded yet: record the refund on each.
        // Newest first, only as many as the refunded amount covers (older extras may already have paid for a bundle).
        var left = amount
        db.transactionDao().getAll()
            .filter { it.sender == customer.phone && it.activity_json.contains("kept as customer balance") && !it.activity_json.contains(REFUND_MARK) }
            .sortedByDescending { it.created_at }
            .takeWhile { tx ->
                val ex = Regex("""(?:Excess|SLSH) ([\d,]+)(?:\.\d+)? kept""").find(tx.activity_json)?.groupValues?.get(1)?.replace(",", "")?.toDoubleOrNull() ?: 0.0
                (left > 0.5).also { left -= ex }
            }
            .forEach { tx ->
                val arr = org.json.JSONArray(tx.activity_json)
                arr.put(org.json.JSONObject().apply {
                    put("id", java.util.UUID.randomUUID().toString())
                    put("timestamp", java.time.Instant.now().toString())
                    put("message", "$REFUND_MARK by ZAAD on $stamp" + (tix?.let { " (Tix $it)" } ?: ""))
                    put("type", "system")
                })
                db.transactionDao().upsert(tx.copy(activity_json = arr.toString()))
            }
        val note = "Refunded SLSH ${"%,.0f".format(amount)} by ZAAD on $stamp"
        db.customerDao().upsert(customer.copy(balance = 0.0, notes = listOf(customer.notes, note).filter { it.isNotBlank() }.joinToString("\n")))
        com.wareejiye.system.data.SmsOut.auto(context, db, com.wareejiye.system.data.SmsOut.AUTO_REFUND, customer.phone,
            com.wareejiye.system.data.SmsOut.refundText(amount, tix))
        return Result(true, note)
    }
}
