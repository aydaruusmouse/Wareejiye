package com.wareejiye.system.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.floor

/**
 * Exchange mode (Settings → Exchange): a customer sends money to this phone (number or merchant), the payment SMS
 * (898 / 222) gives the sender, amount and Tix, and the app pays the sender back in the other currency at the saved rate:
 *
 *   received $10 from 634xxxxxx  →  rate 11,500  →  dial  *220*634xxxxxx*115000#  →  answer PIN  →  order "Transferred"
 *
 * Several rates: each [Rate] covers a range of the received amount (e.g. $1–$49.99 at 11,500, $50+ at 11,600).
 * An amount no rate covers is not paid automatically — the order waits for the operator.
 */
object Exchange {
    private const val PREFS = "wareejiye_exchange"

    /** Received [from] currency, amount range [min]..[max] (max 0 = no maximum), SLSH per $1 [rate]. */
    /**
     * A dollar range [min]..[max] (max 0 = no max) with two rates (SLSH per $1):
     * [rate] when the customer sends $ (paid SLSH = $ × rate), [sell] when the customer sends SLSH
     * (paid $ = SLSH ÷ sell; the SLSH is matched to the range by its dollar value). 0 = that way is not offered.
     * Old rates with from = "SLSH" have their range in SLSH and use [rate].
     */
    /** The category every customer with no category falls back to; its rates are the base rates. */
    const val DEFAULT_CATEGORY = "Default"

    data class Rate(val from: String, val min: Double, val max: Double, val rate: Double, val sell: Double = 0.0,
                    val category: String = DEFAULT_CATEGORY) {
        fun covers(currency: String, amount: Double) =
            from.equals(currency, true) && amount >= min && (max <= 0 || amount <= max)
        fun label(): String {
            val unit = if (from == "USD") "$" else "SLSH "
            val range = if (max > 0) "$unit${fmt(min)} – $unit${fmt(max)}" else "$unit${fmt(min)} and above"
            if (from == "USD") return "$range  →  receive $: ${"%,.0f".format(rate)} · receive SLSH: ${if (sell > 0) "%,.0f".format(sell) else "off"}"
            return "$range  →  1 $ = ${"%,.0f".format(rate)} SLSH"
        }
    }

    /** Amount and currency paid back for one received payment. */
    data class Quote(val rate: Double, val amount: Double, val currency: String)

    /** Default step-1 codes: Telesom ZAAD send money. {PHONE} = the sender, {AMOUNT} = the payout. */
    const val DEFAULT_SLSH_CODE = "*220*{PHONE}*{AMOUNT}#"
    const val DEFAULT_REPLY = "{PIN}"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun fmt(v: Double) = if (v % 1.0 == 0.0) "%,.0f".format(v) else "%,.2f".format(v)

    /** Wareejiye is an exchange app: every payment is paid back at the saved rate (no bundles). */
    @Suppress("UNUSED_PARAMETER") fun enabled(ctx: Context) = true

    fun rates(ctx: Context): List<Rate> = runCatching {
        val arr = JSONArray(prefs(ctx).getString("rates", "[]"))
        (0 until arr.length()).map { i ->
            arr.getJSONObject(i).let { Rate(it.optString("from", "USD"), it.optDouble("min", 0.0), it.optDouble("max", 0.0), it.optDouble("rate", 0.0), it.optDouble("sell", 0.0),
                it.optString("category", DEFAULT_CATEGORY).ifBlank { DEFAULT_CATEGORY }) }
        }.filter { it.rate > 0 || it.sell > 0 }
    }.getOrDefault(emptyList())

    /** Rates for one category (its own tiers). Existing rates have no category, so they are "Default". */
    fun rates(ctx: Context, category: String): List<Rate> {
        val cat = category.ifBlank { DEFAULT_CATEGORY }
        return rates(ctx).filter { it.category.equals(cat, true) }
    }

    /** The base category's DISPLAY name (renameable); its internal key stays "Default" so rates and
     *  customers never need migrating. */
    fun defaultLabel(ctx: Context): String = prefs(ctx).getString("default_label", DEFAULT_CATEGORY) ?: DEFAULT_CATEGORY
    private fun setDefaultLabel(ctx: Context, v: String) = prefs(ctx).edit().putString("default_label", v.trim().ifBlank { DEFAULT_CATEGORY }).apply()

    /** Display name for a stored category key (the base key "Default"/blank → its label; others unchanged). */
    fun categoryLabel(ctx: Context, key: String): String =
        if (key.isBlank() || key.equals(DEFAULT_CATEGORY, true)) defaultLabel(ctx) else key
    /** Stored key for a shown label (inverse of [categoryLabel]). */
    fun categoryKey(ctx: Context, label: String): String =
        if (label.equals(defaultLabel(ctx), true) || label.equals(DEFAULT_CATEGORY, true)) DEFAULT_CATEGORY else label
    /** Category display names (for dropdowns): the base shows its label. */
    fun categoryLabels(ctx: Context): List<String> = categories(ctx).map { categoryLabel(ctx, it) }

    /** Customer categories (internal keys), "Default" always first. Each can carry its own rate tiers. */
    fun categories(ctx: Context): List<String> {
        val arr = runCatching { JSONArray(prefs(ctx).getString("categories", "[]")) }.getOrDefault(JSONArray())
        val extra = (0 until arr.length()).map { arr.optString(it).trim() }.filter { it.isNotBlank() && !it.equals(DEFAULT_CATEGORY, true) }
        return (listOf(DEFAULT_CATEGORY) + extra.distinct())
    }

    private fun saveCategories(ctx: Context, list: List<String>) =
        prefs(ctx).edit().putString("categories", JSONArray(list.filter { !it.equals(DEFAULT_CATEGORY, true) }).toString()).apply()

    /** Add a category (no duplicates, case-insensitive). Returns false if blank or already present. */
    fun addCategory(ctx: Context, name: String): Boolean {
        val n = name.trim()
        if (n.isBlank() || n.equals(defaultLabel(ctx), true) || categories(ctx).any { it.equals(n, true) }) return false
        saveCategories(ctx, categories(ctx) + n); return true
    }

    /**
     * Rename a category. The base (key "Default") can be renamed too — only its label changes, so its
     * rates and customers are untouched. For others, the key is renamed in the list + rates (the caller
     * then moves that category's customers). Returns false for a blank or taken name.
     */
    fun renameCategory(ctx: Context, old: String, new: String): Boolean {
        val n = new.trim()
        if (n.isBlank()) return false
        if (old.equals(DEFAULT_CATEGORY, true)) {
            if (categories(ctx).any { !it.equals(DEFAULT_CATEGORY, true) && it.equals(n, true) }) return false
            setDefaultLabel(ctx, n); return true
        }
        if (n.equals(DEFAULT_CATEGORY, true) || n.equals(defaultLabel(ctx), true)) return false
        if (categories(ctx).any { it.equals(n, true) && !it.equals(old, true) }) return false
        saveCategories(ctx, categories(ctx).map { if (it.equals(old, true)) n else it })
        saveRates(ctx, rates(ctx).map { if (it.category.equals(old, true)) it.copy(category = n) else it })
        return true
    }

    /** Delete a category and its rates. "Default" cannot be deleted. */
    fun deleteCategory(ctx: Context, name: String) {
        if (name.equals(DEFAULT_CATEGORY, true)) return
        saveCategories(ctx, categories(ctx).filterNot { it.equals(name, true) })
        saveRates(ctx, rates(ctx).filterNot { it.category.equals(name, true) })
    }

    /** One rate change: when, what (Added / Changed / Deleted), the rate before and after, and who changed it. */
    data class Change(val at: String, val action: String, val before: String, val after: String, val by: String)

    /** Every rate change, newest first — kept so you can see when the rate changed. */
    fun history(ctx: Context): List<Change> = runCatching {
        val arr = JSONArray(prefs(ctx).getString("history", "[]"))
        (0 until arr.length()).map { i -> arr.getJSONObject(i).let {
            Change(it.optString("at"), it.optString("action"), it.optString("before"), it.optString("after"), it.optString("by"))
        } }
    }.getOrDefault(emptyList())

    private fun record(ctx: Context, action: String, before: Rate?, after: Rate?) {
        val by = BackendSync.account(ctx)?.let { a -> a.username.ifBlank { a.ownerName }.ifBlank { a.businessName } }?.ifBlank { null } ?: "This phone"
        val arr = JSONArray().put(JSONObject().put("at", java.time.Instant.now().toString()).put("action", action)
            .put("before", before?.label().orEmpty()).put("after", after?.label().orEmpty()).put("by", by))
        val old = runCatching { JSONArray(prefs(ctx).getString("history", "[]")) }.getOrDefault(JSONArray())
        for (i in 0 until minOf(old.length(), 999)) arr.put(old.get(i))
        prefs(ctx).edit().putString("history", arr.toString()).apply()
    }

    /** Ranges of the same currency may not overlap; returns the rate it clashes with ([ignore] = the one being edited). */
    fun overlap(ctx: Context, r: Rate, ignore: Rate? = null): Rate? = rates(ctx).filter { it != ignore }.firstOrNull {
        it.from == r.from && it.category.equals(r.category, true) &&
            r.min <= (if (it.max > 0) it.max else Double.MAX_VALUE) && (if (r.max > 0) r.max else Double.MAX_VALUE) >= it.min
    }

    fun addRate(ctx: Context, r: Rate) { saveRates(ctx, rates(ctx) + r); record(ctx, "Added", null, r) }
    fun updateRate(ctx: Context, old: Rate, new: Rate) {
        saveRates(ctx, rates(ctx).map { if (it == old) new else it }); record(ctx, "Changed", old, new)
    }
    fun deleteRate(ctx: Context, r: Rate) { saveRates(ctx, rates(ctx) - r); record(ctx, "Deleted", r, null) }

    /** Rates the admin set for all businesses (from login/sync). Applied only when the admin saved new ones. */
    fun applyAdminRates(ctx: Context, account: JSONObject) {
        val at = account.optString("rates_updated_at")
        if (at.isBlank() || at == prefs(ctx).getString("admin_rates_at", "")) return
        val arr = account.optJSONArray("rates") ?: JSONArray()
        val list = (0 until arr.length()).map { i -> arr.getJSONObject(i).let {
            Rate(it.optString("from", "USD"), it.optDouble("min", 0.0), it.optDouble("max", 0.0), it.optDouble("rate", 0.0), it.optDouble("sell", 0.0),
                it.optString("category", DEFAULT_CATEGORY).ifBlank { DEFAULT_CATEGORY }) } }
            .filter { it.rate > 0 || it.sell > 0 }
        val before = rates(ctx)
        saveRates(ctx, list)
        prefs(ctx).edit().putString("admin_rates_at", at).apply()
        if (before != list.sortedWith(compareBy({ it.from }, { it.min }))) {
            val arrH = JSONArray().put(JSONObject().put("at", java.time.Instant.now().toString()).put("action", "Set by admin")
                .put("before", before.joinToString("; ") { it.label() }).put("after", list.joinToString("; ") { it.label() }).put("by", "Admin"))
            val old = runCatching { JSONArray(prefs(ctx).getString("history", "[]")) }.getOrDefault(JSONArray())
            for (i in 0 until minOf(old.length(), 999)) arrH.put(old.get(i))
            prefs(ctx).edit().putString("history", arrH.toString()).apply()
        }
    }

    fun saveRates(ctx: Context, list: List<Rate>) {
        val arr = JSONArray()
        list.sortedWith(compareBy({ it.category }, { it.from }, { it.min })).forEach {
            arr.put(JSONObject().put("from", it.from).put("min", it.min).put("max", it.max).put("rate", it.rate).put("sell", it.sell).put("category", it.category))
        }
        prefs(ctx).edit().putString("rates", arr.toString()).apply()
    }

    // USSD steps per number type: a normal number (Wallets.NUMBER, the keys used before), a merchant ("m_" keys),
    // or paying a recipient that is itself a merchant ("pm_" keys, the *205 pay-a-merchant flow).
    private fun key(type: String, k: String) = when (type) {
        Wallets.MERCHANT -> "m_$k"
        Wallets.PAY_MERCHANT -> "pm_$k"
        else -> k
    }
    /** Somtel SIMs have their own steps ("s_" keys); Telesom keeps the original keys and defaults. */
    fun isSomtel(network: String) = network.equals("Somtel", true)
    /** Somtel is switched off for now: its SIMs and steps are hidden and never used. Set true to bring it back. */
    const val SOMTEL_ENABLED = false
    /** True for a SIM the app shows and uses (Telesom, plus Somtel when enabled). */
    fun usable(network: String) = SOMTEL_ENABLED || !isSomtel(network)
    private fun nkey(network: String, type: String, k: String) = (if (isSomtel(network)) "s_" else "") + key(type, k)

    /** Step 1 (code dialled) for sending [currency] from a [type] number; step 2 is [reply]. */
    fun code(ctx: Context, currency: String, type: String = Wallets.NUMBER): String =
        prefs(ctx).getString(key(type, "code_$currency"), null)
            ?: if (currency == "SLSH" && type == Wallets.NUMBER) DEFAULT_SLSH_CODE else ""
    /** Balance USSD per currency (the PIN is typed into the prompt). Normal-number Shilling defaults to ZAAD *222#. */
    fun balanceCode(ctx: Context, currency: String, type: String = Wallets.NUMBER): String =
        prefs(ctx).getString(key(type, "balance_$currency"), null)
            ?: if (currency == "SLSH" && type == Wallets.NUMBER) "*222#" else ""
    fun saveBalanceCodes(ctx: Context, type: String, slsh: String, usd: String) {
        prefs(ctx).edit().putString(key(type, "balance_SLSH"), slsh.trim()).putString(key(type, "balance_USD"), usd.trim()).apply()
    }

    /**
     * Send steps for [currency] from a [type] number: step 1 is the code dialled, every next step is typed into
     * the screen that follows (e.g. ["*220*{PHONE}*{AMOUNT}#", "{PIN}"] or ["*712#", "1", "{PHONE}", "{AMOUNT}", "{PIN}"]).
     * Empty = this currency is not sent from that number type.
     */
    fun steps(ctx: Context, currency: String, type: String = Wallets.NUMBER, network: String = "Telesom"): List<String> {
        prefs(ctx).getString(nkey(network, type, "steps_$currency"), null)?.let { saved ->
            return runCatching { JSONArray(saved).let { a -> (0 until a.length()).map { a.getString(it) } } }.getOrDefault(emptyList())
        }
        if (isSomtel(network)) return emptyList()
        return DEFAULT_SEND[key(type, currency)].orEmpty()
    }

    // Telesom ZAAD defaults (normal number / merchant). Editable in Settings → Exchange → USSD steps.
    private val DEFAULT_SEND = mapOf(
        "SLSH" to listOf("*220*{PHONE}*{AMOUNT}#", "{PIN}"),
        "m_SLSH" to listOf("*206*{PHONE}*{AMOUNT}*{ADMINPIN}#", "{PIN}"),
        // Recipient is a merchant: pay-a-merchant USSD (customer paid us from a merchant account).
        "pm_SLSH" to listOf("*205*{RECIPIENT}*{AMOUNT}*{ADMINPIN}#", "{PIN}"),
    )
    private val DEFAULT_BALANCE = mapOf(
        "SLSH" to listOf("*222#", "{PIN}", "1"),
        "USD" to listOf("*888#", "{PIN}", "1"),
        "m_SLSH" to listOf("*201#", "{PIN}"),
        "m_USD" to listOf("*801#", "{PIN}"),
    )
    /** USSD steps set in the portal (account.ussd_steps): saved for Telesom, both number types. Phones can't edit them. */
    fun applyPortalSteps(ctx: Context, account: JSONObject) {
        ctx.getSharedPreferences("wareejiye_exchange", Context.MODE_PRIVATE).edit()
            .putBoolean("ussd_steps_show", account.optBoolean("ussd_steps_show", true))
            .putBoolean("min_show", account.optBoolean("min_show", true))
            .putInt("send_delay_seconds", account.optInt("send_delay_seconds", 0))
            .putString("exchange_rates", account.optString("exchange_rates", "both").let { if (it in listOf("both", "usd", "slsh")) it else "both" })
            .apply()
        // Minimum set by admin in the portal: applied once per change (the business may change it after, when shown).
        val minAt = account.optString("min_at", "")
        if (minAt.isNotBlank() && minAt != prefs(ctx).getString("min_at_applied", "")) {
            saveMinimum(ctx, account.optDouble("min_slsh", 0.0), account.optDouble("min_usd", 0.0), belowMinAction(ctx))
            prefs(ctx).edit().putString("min_at_applied", minAt).apply()
        }
        runCatching { com.wareejiye.system.ui.more.SupportInfo.save(ctx, account) }
        val all = account.optJSONObject("ussd_steps") ?: return
        for (type in listOf(Wallets.MERCHANT, Wallets.NUMBER, Wallets.PAY_MERCHANT)) {
            val m = all.optJSONObject(type) ?: continue
            fun list(k: String) = m.optJSONArray(k)?.let { a -> (0 until a.length()).map { a.optString(it) } }
            list("steps_SLSH")?.let { saveSteps(ctx, "SLSH", type, it) }
            list("steps_USD")?.let { saveSteps(ctx, "USD", type, it) }
            list("bsteps_SLSH")?.let { saveBalanceSteps(ctx, "SLSH", type, it) }
            list("bsteps_USD")?.let { saveBalanceSteps(ctx, "USD", type, it) }
        }
    }

    fun saveSteps(ctx: Context, currency: String, type: String, steps: List<String>, network: String = "Telesom") {
        val clean = steps.map { it.trim() }.filter { it.isNotEmpty() }
        prefs(ctx).edit().putString(nkey(network, type, "steps_$currency"), JSONArray(clean).toString()).apply()
    }

    /** Balance steps: step 1 dialled, then the answers (e.g. ["*222#", "{PIN}"]). Empty = not checked. */
    fun balanceSteps(ctx: Context, currency: String, type: String = Wallets.NUMBER, network: String = "Telesom"): List<String> {
        prefs(ctx).getString(nkey(network, type, "bsteps_$currency"), null)?.let { saved ->
            return runCatching { JSONArray(saved).let { a -> (0 until a.length()).map { a.getString(it) } } }.getOrDefault(emptyList())
        }
        if (isSomtel(network)) return emptyList()
        return DEFAULT_BALANCE[key(type, currency)].orEmpty()
    }
    fun saveBalanceSteps(ctx: Context, currency: String, type: String, steps: List<String>, network: String = "Telesom") {
        val clean = steps.map { it.trim() }.filter { it.isNotEmpty() }
        prefs(ctx).edit().putString(nkey(network, type, "bsteps_$currency"), JSONArray(clean).toString()).apply()
    }

    fun reply(ctx: Context, type: String = Wallets.NUMBER): String =
        prefs(ctx).getString(key(type, "reply"), DEFAULT_REPLY)?.ifBlank { DEFAULT_REPLY } ?: DEFAULT_REPLY
    fun saveUssd(ctx: Context, type: String, slshCode: String, usdCode: String, reply: String) {
        prefs(ctx).edit().putString(key(type, "code_SLSH"), slshCode.trim()).putString(key(type, "code_USD"), usdCode.trim())
            .putString(key(type, "reply"), reply.trim().ifBlank { DEFAULT_REPLY }).apply()
    }

    // Minimum received: a payment smaller than this (customer's total in that currency) is not exchanged. Default $5; Shilling none (0).
    const val BELOW_MIN_KEEP = "keep"      // kept in the customer's balance + reminder SMS; paid when they top up
    const val BELOW_MIN_REFUND = "refund"  // sent back to the customer from the receiving number

    /** Seconds a received exchange order is held as Pending before it is sent (0 = immediate). Set per business in the portal. */
    fun sendDelaySeconds(ctx: Context): Int = prefs(ctx).getInt("send_delay_seconds", 0).coerceIn(0, 600)

    /** Which exchange rates this business may set and offer (portal): "both" | "usd" | "slsh". */
    fun ratesAllowed(ctx: Context): String = prefs(ctx).getString("exchange_rates", "both")?.takeIf { it in listOf("both", "usd", "slsh") } ?: "both"
    /** Dollar rate = the customer sends $ (receive $ → pay SLSH). */
    fun usdRateAllowed(ctx: Context) = ratesAllowed(ctx) != "slsh"
    /** Shilling rate = the customer sends SLSH (receive SLSH → pay $). */
    fun slshRateAllowed(ctx: Context) = ratesAllowed(ctx) != "usd"

    fun minPayout(ctx: Context, currency: String): Double =
        prefs(ctx).getFloat("minrecv_$currency", 0f).toDouble()
    fun belowMinAction(ctx: Context): String = prefs(ctx).getString("below_min", BELOW_MIN_KEEP) ?: BELOW_MIN_KEEP
    fun saveMinimum(ctx: Context, slsh: Double, usd: Double, action: String) =
        prefs(ctx).edit().putFloat("minrecv_SLSH", slsh.toFloat()).putFloat("minrecv_USD", usd.toFloat()).putString("below_min", action).apply()

    /**
     * What the sender gets back: dollars received × rate in SLSH (whole shillings, rounded down),
     * or shillings received ÷ rate in dollars (cents, rounded down). Null when no rate covers the amount.
     */
    /** Quote using [category]'s own rates (a customer with no category passes "Default"). */
    fun quote(ctx: Context, currency: String, amount: Double, category: String = DEFAULT_CATEGORY): Quote? {
        // A direction the portal turned off is not paid automatically — the order waits for the operator.
        if (currency.equals("USD", true) && !usdRateAllowed(ctx)) return null
        if (currency.equals("SLSH", true) && !slshRateAllowed(ctx)) return null
        return quote(rates(ctx, category), currency, amount)
    }

    fun quote(rates: List<Rate>, currency: String, amount: Double): Quote? {
        val usd = rates.filter { it.from.equals("USD", true) }
        if (currency.equals("USD", true)) {
            val r = usd.filter { it.rate > 0 && it.covers("USD", amount) }.maxByOrNull { it.min } ?: return null
            return Quote(r.rate, floor(amount * r.rate + 1e-6), "SLSH")
        }
        // SLSH received: the range is matched by the dollar value at that range's receive-SLSH rate.
        usd.filter { it.sell > 0 && it.covers("USD", amount / it.sell) }.maxByOrNull { it.min }?.let { r ->
            return Quote(r.sell, floor(amount / r.sell * 100 + 1e-6) / 100, "USD")
        }
        val r = rates.filter { it.from.equals("SLSH", true) && it.rate > 0 && it.covers("SLSH", amount) }.maxByOrNull { it.min } ?: return null
        return Quote(r.rate, floor(amount / r.rate * 100 + 1e-6) / 100, "USD")
    }

    fun money(amount: Double, currency: String) =
        if (currency == "USD") "$" + "%,.2f".format(amount) else "SLSH " + "%,.0f".format(amount)

    /** Number as dialled: local 9 digits (252 / 00252 prefix removed). */
    fun dialNumber(phone: String): String {
        val d = phone.filter { it.isDigit() }
        return if (d.length > 9 && (d.startsWith("252") || d.startsWith("00252"))) d.takeLast(9) else d
    }

    /** USSD amount: SLSH as a whole number, USD with cents only when needed (10 / 10.5 / 10.25). */
    fun ussdAmount(amount: Double, currency: String): String =
        if (currency == "SLSH" || amount % 1.0 == 0.0) "%.0f".format(amount)
        else "%.2f".format(amount).trimEnd('0').trimEnd('.')
}
