package com.wareejiye.system.data

import android.content.Context

/**
 * Bundle categories. A package belongs to the category of its USSD code: *134*… = Casri, *137*… = Unlimited/Dhamays,
 * *136*… = Cupped. Names are editable and new categories (name + USSD code) can be added on the Packages page.
 * Orders are attached to a category; the amount paid picks the exact bundle inside it (0.12 / 0.25 / 0.5 / 1 …).
 */
object Categories {
    private const val PREFS = "hage_categories"
    private val DEFAULTS = linkedMapOf("134" to "Casri Bundle", "137" to "Dhamays Unlimited", "136" to "VIP bundle")

    /** USSD short code of a package: "*134*{RECHARGE}*12*{PIN}#" → "134"; "" when the code has none. */
    fun codeOf(p: PriceEntryEntity): String =
        Regex("""^\s*\*(\d+)""").find(p.ussd_service_code)?.groupValues?.get(1).orEmpty()

    /** code → name: saved names, defaults, then any code used by a package (named after its first package). */
    fun all(ctx: Context, packages: List<PriceEntryEntity>): LinkedHashMap<String, String> {
        val saved = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).all.mapValues { it.value.toString() }
        val out = LinkedHashMap<String, String>()
        DEFAULTS.forEach { (c, n) -> if (saved[c] == null && packages.none { codeOf(it) == c }) return@forEach; out[c] = saved[c] ?: n }
        saved.forEach { (c, n) -> out.putIfAbsent(c, n) }
        packages.sortedBy { it.amount }.forEach { p -> codeOf(p).takeIf { it.isNotEmpty() }?.let { c -> out.putIfAbsent(c, DEFAULTS[c] ?: p.service) } }
        return out
    }

    /** Every category the business has: built-in ones plus those added on the Packages page (code → name). */
    /** Categories that have at least one enabled package (for every category dropdown), code → name. */
    fun active(ctx: Context, packages: List<PriceEntryEntity>): LinkedHashMap<String, String> {
        val on = packages.filter { it.enabled }
        return LinkedHashMap(all(ctx, on).filterKeys { c -> on.any { codeOf(it) == c } })
    }

    fun known(ctx: Context): LinkedHashMap<String, String> {
        val saved = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).all.mapValues { it.value.toString() }
        val out = LinkedHashMap<String, String>()
        DEFAULTS.forEach { (c, n) -> out[c] = saved[c] ?: n }
        saved.forEach { (c, n) -> out.putIfAbsent(c, n) }
        return out
    }

    fun save(ctx: Context, code: String, name: String) =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(code.filter { it.isDigit() }, name.trim()).apply()

    fun remove(ctx: Context, code: String) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(code).apply()

    /** Category name of a bundle given by its service name and price ("Casri Bundle"); null when unknown. */
    fun nameFor(ctx: Context, packages: List<PriceEntryEntity>, service: String, price: Double): String? {
        val p = packages.firstOrNull { it.service.equals(service, true) && it.amount == price }
            ?: packages.firstOrNull { it.service.equals(service, true) } ?: return null
        val code = codeOf(p).ifEmpty { return null }
        return all(ctx, packages)[code]
    }

    /** "Casri · *134#" */
    fun label(@Suppress("UNUSED_PARAMETER") code: String, name: String) = name   // category name only, no USSD code

    /**
     * Bundle of [code] for [amount] (shilling amounts ≥ 100 use shilling bundles, smaller amounts dollar bundles):
     * exact price → bundle whose min–max covers it → biggest bundle the amount pays for. Null when the amount is below
     * the cheapest bundle of the category.
     */
    fun bundleFor(packages: List<PriceEntryEntity>, code: String, amount: Double): PriceEntryEntity? {
        val list = packages.filter { it.enabled && codeOf(it) == code && (it.amount >= 100) == (amount >= 100) }
        fun covers(p: PriceEntryEntity): Boolean {
            val min = if (p.min_amount > 0) p.min_amount else p.amount
            val max = if (p.max_amount > 0) p.max_amount else p.amount
            return amount in min..max
        }
        return list.firstOrNull { it.amount == amount }
            ?: list.filter { covers(it) }.maxByOrNull { it.amount }
            ?: list.filter { (if (it.min_amount > 0) it.min_amount else it.amount) <= amount }.maxByOrNull { it.amount }
    }

    /** Cheapest bundle of the category in the amount's currency (used when the payment is too small → wait for top-up). */
    fun cheapest(packages: List<PriceEntryEntity>, code: String, amount: Double): PriceEntryEntity? =
        packages.filter { it.enabled && codeOf(it) == code && (it.amount >= 100) == (amount >= 100) }.minByOrNull { it.amount }
}
