package com.hage.system.data

import android.content.Context

/**
 * Profit settings (Settings → Profit & exchange rate) and the per-order calculation used by Reports.
 *
 *  revenue (USD) = what the customer paid, SLSH converted at [slshPerUsd]
 *  cost (USD)    = bundle value taken from the reseller balance ÷ [resellerRate]  (e.g. $1 buys $1.17 balance)
 *  profit        = revenue − cost
 */
object Profit {
    private const val PREFS = "hage_profit"
    const val DEFAULT_SLSH_PER_USD = 8500.0
    const val DEFAULT_RESELLER_RATE = 1.17

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun slshPerUsd(ctx: Context) = prefs(ctx).getFloat("slsh_per_usd", DEFAULT_SLSH_PER_USD.toFloat()).toDouble()
    fun resellerRate(ctx: Context) = prefs(ctx).getFloat("reseller_rate", DEFAULT_RESELLER_RATE.toFloat()).toDouble()
    fun save(ctx: Context, slshPerUsd: Double, resellerRate: Double) {
        prefs(ctx).edit().putFloat("slsh_per_usd", slshPerUsd.toFloat()).putFloat("reseller_rate", resellerRate.toFloat()).apply()
    }

    /** Price as paid: "SLSH 2,000 (≈ $0.24)" or "$1.00". */
    fun priceLabel(ctx: Context, tx: TransactionEntity): String =
        if (tx.currency == "SLSH") "SLSH " + "%,.0f".format(tx.price) + "  (≈ $" + "%,.2f".format(tx.price / slshPerUsd(ctx)) + ")"
        else "$" + "%,.2f".format(tx.price)

    /** Profit in USD for one order: price converted with the exchange rate − bundle data. */
    fun orderProfit(ctx: Context, tx: TransactionEntity): Double =
        (if (tx.currency == "SLSH") tx.price / slshPerUsd(ctx) else tx.price) - tx.data

    /** "$0.115" or "−$0.819" (sign before the dollar). */
    fun usdSigned(v: Double, decimals: Int = 3): String = (if (v < 0) "−$" else "$") + "%,.${decimals}f".format(kotlin.math.abs(v))

    /**
     * Extra the customer paid on top of the bundle price (same currency as the payment), or 0.
     * The bundle price is the package with the same service whose Data matches the order.
     */
    fun extraPaid(tx: TransactionEntity, packages: List<PriceEntryEntity>): Double {
        if (tx.currency != "SLSH" || tx.service.isBlank()) return 0.0
        // Recorded when the payment was matched — includes earlier top-ups combined into this order.
        EXCESS.find(tx.activity_json)?.groupValues?.get(1)?.replace(",", "")?.toDoubleOrNull()?.let { return it }
        val pkg = packages.filter { it.service == tx.service }.let { l -> l.firstOrNull { kotlin.math.abs(it.data_cost - tx.data) < 0.0001 } ?: l.singleOrNull() }
            ?: return 0.0
        val max = if (pkg.max_amount > 0) pkg.max_amount else pkg.amount   // within min..max nothing is extra
        return (tx.price - max).takeIf { it > 0.0 } ?: 0.0
    }

    /** Price of the bundle actually sent (package with the order's service + Data), else paid − extra. */
    fun bundlePrice(tx: TransactionEntity, packages: List<PriceEntryEntity>): Double =
        tx.price - extraPaid(tx, packages)   // what the bundle was charged: paid minus what went to the wallet

    private val EXCESS = Regex("""Excess ([\d,]+(?:\.\d+)?) kept""")

    /** One order's money, all in USD. */
    data class Line(val revenue: Double, val bundleValue: Double, val cost: Double) {
        val profit get() = revenue - cost
    }

    class Calculator(ctx: Context, packages: List<PriceEntryEntity>) {
        private val rate = slshPerUsd(ctx).takeIf { it > 0 } ?: DEFAULT_SLSH_PER_USD
        private val reseller = resellerRate(ctx).takeIf { it > 0 } ?: DEFAULT_RESELLER_RATE
        // Bundle value per package: exact (service + price), then any package of the same service.
        private val byServicePrice = packages.filter { it.bundle_value > 0 }.associateBy { it.service.lowercase() to it.amount }
        private val byService = packages.filter { it.bundle_value > 0 }.groupBy { it.service.lowercase() }

        fun toUsd(amount: Double, currency: String) = if (currency == "SLSH") amount / rate else amount

        fun bundleValue(tx: TransactionEntity): Double =
            byServicePrice[tx.service.lowercase() to tx.price]?.bundle_value
                ?: byService[tx.service.lowercase()]?.singleOrNull()?.bundle_value
                ?: 0.0

        fun line(tx: TransactionEntity): Line {
            val value = bundleValue(tx)
            return Line(toUsd(tx.price, tx.currency), value, value / reseller)
        }
    }
}
