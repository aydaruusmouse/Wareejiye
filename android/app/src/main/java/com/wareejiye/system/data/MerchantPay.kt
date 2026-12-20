package com.wareejiye.system.data

import android.content.Context
import org.json.JSONObject

/**
 * How to pay a given customer back, remembered per sender number. Some customers pay us FROM a merchant
 * account: the payment SMS shows a 9-digit number that has no personal ZAAD account, so the normal payout
 * fails ("no ZAAD account"). Their real account is the merchant's short number, paid with a different USSD
 * (*205*{merchant}*{amount}*{adminpin}# → PIN).
 *
 * The operator fixes a failed order once (Transaction detail → Fix payout): either a normal number that has
 * an account, or the merchant number paid as a merchant. The choice is saved here keyed by the sender, so
 * the next payment from that same number is paid the right way automatically.
 *
 *  [number]     the number the payout is actually sent to (a normal 9-digit, or the short merchant number)
 *  [asMerchant] true = use the merchant "pay a merchant" USSD ([Wallets.PAY_MERCHANT]); false = the normal flow
 */
object MerchantPay {
    private const val PREFS = "wareejiye_merchant_pay"
    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Sender numbers are stored by their last 9 digits (252 / +252 prefixes removed), so any form matches. */
    private fun key(sender: String): String = sender.filter { it.isDigit() }.takeLast(9)

    data class Override(val number: String, val asMerchant: Boolean)

    fun get(ctx: Context, sender: String): Override? {
        val k = key(sender)
        if (k.isBlank()) return null
        val raw = prefs(ctx).getString(k, null) ?: return null
        return runCatching {
            val o = JSONObject(raw)
            val num = o.optString("number").filter { it.isDigit() }
            if (num.isBlank()) null else Override(num, o.optBoolean("merchant", false))
        }.getOrNull()
    }

    fun set(ctx: Context, sender: String, number: String, asMerchant: Boolean) {
        val k = key(sender)
        if (k.isBlank()) return
        val num = number.filter { it.isDigit() }
        if (num.isBlank()) { clear(ctx, sender); return }
        prefs(ctx).edit().putString(k, JSONObject().put("number", num).put("merchant", asMerchant).toString()).apply()
    }

    fun clear(ctx: Context, sender: String) {
        val k = key(sender)
        if (k.isNotBlank()) prefs(ctx).edit().remove(k).apply()
    }
}
