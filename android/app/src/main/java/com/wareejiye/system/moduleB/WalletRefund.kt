package com.wareejiye.system.moduleB

import android.content.Context
import android.util.Log
import com.wareejiye.system.data.Exchange
import com.wareejiye.system.data.HageRoomDatabase
import com.wareejiye.system.data.Wallets
import com.wareejiye.system.ussd.PlaceholderUssd
import com.wareejiye.system.ussd.SendMoneyUssdInteractive
import com.wareejiye.system.ussd.UssdExecutor
import com.wareejiye.system.ussd.UssdResult
import java.time.Instant
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Refunds a customer's Shilling wallet from the receiving number, with the send steps set in
 * Settings → USSD steps for that number's type:
 *   normal number:  *220*{PHONE}*{AMOUNT}#  →  {PIN}
 *   merchant:       *206*{PHONE}*{AMOUNT}*{ADMINPIN}#  →  {PIN}
 * ZAAD confirms by SMS after the PIN, so an unclear USSD reply is "waiting for ZAAD's SMS": the wallet becomes 0
 * when that SMS arrives ([confirmFromSms]), and the same customer cannot be refunded again while it waits.
 */
object WalletRefund {
    private const val TAG = "HageRefund"
    const val TELESOM = "Telesom"
    private const val WAIT_MINUTES = 10L

    private val SUCCESS = listOf("u dirtay", "u wareejisay", "waxaad dirtay", "la diray", "success", "guul", "sent")
    private val FAILURE = listOf("khalad", "ma haysid", "kuma filna", "ku filna", "failed", "incorrect", "invalid", "error", "ma guulaysan", "lama")

    data class Result(val ok: Boolean, val message: String)

    /** Written on each order whose extra was refunded; order details look for it. */
    const val REFUND_MARK = "Extra refunded"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("wareejiye_wallet_refund", Context.MODE_PRIVATE)
    private fun key(phone: String) = phone.filter { it.isDigit() }.takeLast(9)

    /** A refund to [phone] was dialled and is waiting for ZAAD's SMS (blocks a second refund). */
    fun pendingFor(ctx: Context, phone: String): Boolean {
        val at = prefs(ctx).getString("at_" + key(phone), null)?.let { runCatching { Instant.parse(it) }.getOrNull() } ?: return false
        return at.isAfter(Instant.now().minusSeconds(WAIT_MINUTES * 60))
    }

    suspend fun refund(context: Context, db: HageRoomDatabase, customerPhone: String): Result {
        val customer = db.customerDao().getByPhone(customerPhone) ?: return Result(false, "Customer not found")
        val amount = customer.balance
        if (amount <= 0) return Result(false, "Wallet is empty")
        if (pendingFor(context, customer.phone)) return Result(false,
            "A refund to ${customer.phone} was already dialled — waiting for ZAAD's SMS. Check the ZAAD statement before trying again.")
        val route = Wallets.receiveRoute(context, db) ?: return Result(false, "No receiving number — choose it in Settings → Numbers")
        val type = Wallets.receiveType(context)
        val steps = Exchange.steps(context, "SLSH", type)
        if (steps.isEmpty()) return Result(false, "Set the ${Wallets.label(type)} Shilling send steps in Settings → USSD steps")
        val pin = com.wareejiye.system.data.SimPins.forRoute(context, route)
        if (pin.isBlank() && steps.any { it.contains("{PIN}") }) return Result(false, "Set the ServicePin in Settings → Security pins first")
        val admin = com.wareejiye.system.data.SimPins.adminFor(context, route)
        if (admin.isBlank() && steps.any { it.contains("{ADMINPIN}") }) return Result(false, "Set the AdminPin in Settings → Security pins first")

        val phone = Exchange.dialNumber(customer.phone)
        val amountText = Exchange.ussdAmount(amount, "SLSH")
        val pinDigits = PlaceholderUssd.resolvePinDigitsForUssd(pin)
        val adminDigits = PlaceholderUssd.resolvePinDigitsForUssd(admin)
        fun fill(s: String) = s.replace("{PHONE}", phone).replace("{RECIPIENT}", phone).replace("{AMOUNT}", amountText)
            .replace("{ADMINPIN}", adminDigits).replace("{PIN}", pinDigits)

        Log.i(TAG, "Refund SLSH $amountText to $phone from ${route.sim_no} (${Wallets.label(type)})")
        prefs(context).edit().putString("at_" + key(customer.phone), Instant.now().toString())
            .putString("amt_" + key(customer.phone), amount.toString()).apply()
        val results = com.wareejiye.system.data.DialLock.during("Sending refund…", "${"%,.0f".format(amount)} → $phone") {
            SendMoneyUssdInteractive.dialThenReplies(context, UssdExecutor(context, route.subscription_id), fill(steps[0]), steps.drop(1).map { fill(it) })
        }
        // ZAAD's last screen can echo what was typed: never keep or log the PINs.
        val text = results.filterIsInstance<UssdResult.Message>().joinToString("\n") { it.text }
            .let { t -> listOf(pinDigits, adminDigits).filter { it.length >= 4 }.fold(t) { acc, p -> acc.replace(p, "****") } }
        val failed = results.filterIsInstance<UssdResult.Failure>().firstOrNull()
        Log.i(TAG, "Refund reply: ${text.take(200)}")
        val refused = FAILURE.any { text.contains(it, true) }
        if (failed != null && (failed.code == UssdResult.FAILURE_USSD_LAUNCH || text.isBlank()) || refused) {
            clearPending(context, customer.phone)   // clearly not sent: may try again
            return Result(false, (failed?.message ?: text).ifBlank { "USSD failed" }.take(160))
        }
        if (SUCCESS.any { text.contains(it, true) }) {
            markRefunded(context, db, customer.phone, amount, Regex("""Tix:\s*(\d+)""").find(text)?.groupValues?.get(1))
            return Result(true, "Refunded SLSH ${"%,.0f".format(amount)}")
        }
        return Result(true, "Dialled — the wallet becomes 0 when ZAAD's SMS confirms (do not refund again)")
    }

    private fun clearPending(ctx: Context, phone: String) =
        prefs(ctx).edit().remove("at_" + key(phone)).remove("amt_" + key(phone)).apply()

    /** ZAAD's "sent" SMS for a waiting wallet refund (same number and amount): sets the wallet to 0. */
    suspend fun confirmFromSms(ctx: Context, db: HageRoomDatabase, to: String, amount: Double, currency: String, tix: String): Boolean {
        if (currency != "SLSH" || !pendingFor(ctx, to)) return false
        val expected = prefs(ctx).getString("amt_" + key(to), null)?.toDoubleOrNull() ?: return false
        if (kotlin.math.abs(expected - amount) > 0.5) return false
        val customer = db.customerDao().getAll().firstOrNull { key(it.phone) == key(to) } ?: return false
        markRefunded(ctx, db, customer.phone, amount, tix)
        return true
    }

    private suspend fun markRefunded(context: Context, db: HageRoomDatabase, customerPhone: String, amount: Double, tix: String?) {
        clearPending(context, customerPhone)
        val customer = db.customerDao().getByPhone(customerPhone) ?: return
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
        // Orders whose extra went into this wallet and were not refunded yet: record the refund on each.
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
                    put("timestamp", Instant.now().toString())
                    put("message", "$REFUND_MARK by ZAAD on $stamp" + (tix?.let { " (Tix $it)" } ?: ""))
                    put("type", "system")
                })
                db.transactionDao().upsert(tx.copy(activity_json = arr.toString()))
            }
        val note = "Refunded SLSH ${"%,.0f".format(amount)} by ZAAD on $stamp" + (tix?.let { " (Tix $it)" } ?: "")
        db.customerDao().upsert(customer.copy(balance = 0.0, notes = listOf(customer.notes, note).filter { it.isNotBlank() }.joinToString("\n")))
        runCatching {
            com.wareejiye.system.data.SmsOut.auto(context, db, com.wareejiye.system.data.SmsOut.AUTO_REFUND, customer.phone,
                com.wareejiye.system.data.SmsOut.refundText(amount, tix))
        }
    }
}
