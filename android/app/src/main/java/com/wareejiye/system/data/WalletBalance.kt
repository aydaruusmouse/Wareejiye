package com.wareejiye.system.data

import android.content.Context
import android.util.Log

/**
 * The two wallet balances shown on top of Home: Dollar and Shilling.
 *
 * Updated from:
 *  - every 222 / 898 SMS (money received or sent): "… Hadhaagaagu waa $12.50" / "Haraagaagu waa SLSH150,000"
 *  - the ZAAD reply after a transfer (when it shows the new balance)
 *  - SIMs → refresh on the Telesom SIM (balance USSD, Settings → Exchange → Balance USSD)
 */
object WalletBalance {
    private const val TAG = "WareejiyeBalance"
    private const val PREFS = "wareejiye_wallet"

    data class Value(val amount: Double, val at: Long, val source: String)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun usd(ctx: Context): Value? = read(ctx, "USD")
    fun slsh(ctx: Context): Value? = read(ctx, "SLSH")

    private fun read(ctx: Context, cur: String): Value? {
        val p = prefs(ctx)
        if (!p.contains("amt_$cur")) return null
        return Value(p.getString("amt_$cur", "0")!!.toDoubleOrNull() ?: 0.0, p.getLong("at_$cur", 0), p.getString("src_$cur", "").orEmpty())
    }

    fun save(ctx: Context, currency: String, amount: Double, source: String) {
        prefs(ctx).edit().putString("amt_$currency", amount.toString()).putLong("at_$currency", System.currentTimeMillis())
            .putString("src_$currency", source).apply()
        Log.i(TAG, "$currency balance = $amount ($source)")
    }

    /**
     * Reads the balance(s) in [text] and saves them. Returns what was found (currency → amount).
     * Only an amount right after a balance word counts — never the amount that was sent or received.
     */
    fun updateFrom(ctx: Context, text: String, source: String, channelCurrency: String? = null): Map<String, Double> {
        val found = parse(text, channelCurrency)
        found.forEach { (cur, amt) -> save(ctx, cur, amt, source) }
        return found
    }

    /** Balance words: Hadhaaga / Haraaga (all spellings), Balance, Baaqi. */
    private val BALANCE = Regex(
        """(?:hadh?aag\w*|haraag\w*|baaqi\w*|balance)(?:\s+(?:cusub\w*|kaagu|ku\s+haray|is|now))?\s*(?:waa|is|:)?\s*:?\s*""" +
            """(\$|USD|SLSH|SLS|SH)?\s*:?\s*(?:\$|USD|SLSH|SLS)?\s*([\d][\d,]*(?:\.\d+)?)\s*(USD|SLSH|SLS|\$)?""",
        RegexOption.IGNORE_CASE
    )

    /** [channelCurrency]: the balance in a 222 SMS is Shilling and in an 898 SMS Dollar, whatever sign it has. */
    fun parse(text: String, channelCurrency: String? = null): Map<String, Double> {
        val out = linkedMapOf<String, Double>()
        BALANCE.findAll(text).forEach { m ->
            val amount = m.groupValues[2].replace(",", "").toDoubleOrNull() ?: return@forEach
            val mark = (m.groupValues[1].ifBlank { m.groupValues[3] }).uppercase()
            val cur = channelCurrency ?: when (mark) {
                "$", "USD" -> "USD"
                "SLSH", "SLS", "SH" -> "SLSH"
                else -> com.wareejiye.system.moduleA.Currency.guess(amount)
            }
            if (cur !in out) out[cur] = amount
        }
        return out
    }
}

/** SIMs → refresh on the Telesom SIM: dials the balance USSD(s) and saves Dollar / Shilling. */
object WalletBalanceCheck {
    /** Returns a short message for the toast. */
    suspend fun refresh(ctx: Context, route: SimRouteEntity): String {
        val prefs = com.wareejiye.system.ussd.SecurePrefs(ctx)
        val pin = SimPins.forRoute(ctx, route)
        if (pin.isBlank()) return "Set the PIN in Settings → Money PIN first"
        val type = Wallets.typeOf(ctx, route.id)   // normal number and merchant check the balance differently
        val all = listOf("SLSH", "USD").associateWith { Exchange.balanceSteps(ctx, it, type, route.network) }.filterValues { it.isNotEmpty() }
        if (all.isEmpty()) return "Set the ${route.network} ${Wallets.label(type)} balance steps in Settings → Exchange"
        val pinDigits = com.wareejiye.system.ussd.PlaceholderUssd.resolvePinDigitsForUssd(pin)
        // A second tap while a check (or a send) is on screen would steal its popups and mix up the answers.
        if (com.wareejiye.system.ussd.UssdSession.lock.isLocked) return "Busy with another USSD — try again in a moment"
        val found = linkedMapOf<String, Double>()
        com.wareejiye.system.ussd.UssdSession.lock.lock()
        try { for ((cur, steps) in all) {
            val adminDigits = com.wareejiye.system.ussd.PlaceholderUssd.resolvePinDigitsForUssd(SimPins.adminFor(ctx, route))
            val filled = steps.map { it.replace("{ADMINPIN}", adminDigits).replace("{PIN}", pinDigits) }
            val results = com.wareejiye.system.ussd.SendMoneyUssdInteractive.dialThenReplies(
                ctx, com.wareejiye.system.ussd.UssdExecutor(ctx, route.subscription_id), filled[0], filled.drop(1))
            val text = results.filterIsInstance<com.wareejiye.system.ussd.UssdResult.Message>().joinToString("\n") { it.text }
            android.util.Log.i("WareejiyeBalance", "Balance $cur ${steps[0]} → ${text.take(200)}")
            found += WalletBalance.updateFrom(ctx, text, "SIM refresh ${route.sim_no}", cur)
            kotlinx.coroutines.delay(1500)
        } } finally { com.wareejiye.system.ussd.UssdSession.lock.unlock() }
        return if (found.isEmpty()) "Could not read the balance — try again"
        else found.entries.joinToString("  ·  ") { (c, a) -> Exchange.money(a, c) }
    }
}
