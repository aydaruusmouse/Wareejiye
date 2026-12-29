package com.wareejiye.system.data

import android.content.Context
import org.json.JSONArray

/**
 * Customer categories, each with its own exchange rates (Exchange rates screen). Starts with "Qof caadi ah"
 * (the default: every customer not given another category) and "Wastaad". The operator can add, rename and delete
 * categories and move a customer to another one (Customers → customer → Category).
 *
 * A rate belongs to one category ([Exchange.Rate.cat]; blank = the default). An order is priced with its sender's
 * category; when that category has no rate covering the amount, the default category's rates are used.
 */
object CustomerCategories {
    private const val PREFS = "wareejiye_customer_categories"
    val STARTERS = listOf("Qof caadi ah", "Wastaad")

    private fun p(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun key(phone: String) = "c_" + Exchange.dialNumber(phone)

    /** All categories, the default first. */
    fun all(ctx: Context): List<String> = runCatching {
        val arr = JSONArray(p(ctx).getString("list", null) ?: return STARTERS)
        (0 until arr.length()).map { arr.getString(it) }.filter { it.isNotBlank() }.ifEmpty { STARTERS }
    }.getOrDefault(STARTERS)

    fun default(ctx: Context): String = all(ctx).first()
    fun isDefault(ctx: Context, name: String) = name.isBlank() || name == default(ctx)

    private fun save(ctx: Context, list: List<String>) = p(ctx).edit().putString("list", JSONArray(list).toString()).apply()

    /** The customer's category; the default when none was set. */
    fun of(ctx: Context, phone: String): String {
        val c = p(ctx).getString(key(phone), null)
        return if (c != null && c in all(ctx)) c else default(ctx)
    }

    fun set(ctx: Context, phone: String, category: String) {
        if (Exchange.dialNumber(phone).isBlank()) return
        if (isDefault(ctx, category)) p(ctx).edit().remove(key(phone)).apply()
        else p(ctx).edit().putString(key(phone), category).apply()
    }

    /** Returns an error message, or null when added. */
    fun add(ctx: Context, name: String): String? {
        val n = name.trim()
        if (n.isBlank()) return "Enter a name"
        if (all(ctx).any { it.equals(n, true) }) return "'$n' already exists"
        save(ctx, all(ctx) + n); return null
    }

    /** Renames a category; its customers and rates move with it. */
    fun rename(ctx: Context, old: String, new: String): String? {
        val n = new.trim()
        if (n.isBlank()) return "Enter a name"
        if (n != old && all(ctx).any { it.equals(n, true) }) return "'$n' already exists"
        save(ctx, all(ctx).map { if (it == old) n else it })
        val e = p(ctx).edit()
        p(ctx).all.forEach { (k, v) -> if (k.startsWith("c_") && v == old) e.putString(k, n) }
        e.apply()
        Exchange.saveRates(ctx, Exchange.allRates(ctx).map { if (it.cat == old) it.copy(cat = n) else it })
        return null
    }

    /** Deletes a category (not the default): its customers go back to the default and its rates are removed. */
    fun delete(ctx: Context, name: String): String? {
        if (isDefault(ctx, name)) return "The default category can't be deleted"
        save(ctx, all(ctx) - name)
        val e = p(ctx).edit()
        p(ctx).all.forEach { (k, v) -> if (k.startsWith("c_") && v == name) e.remove(k) }
        e.apply()
        Exchange.saveRates(ctx, Exchange.allRates(ctx).filter { it.cat != name })
        return null
    }

    /** How many customers are in each non-default category. */
    fun counts(ctx: Context): Map<String, Int> =
        p(ctx).all.filterKeys { it.startsWith("c_") }.values.mapNotNull { it as? String }.groupingBy { it }.eachCount()
}
