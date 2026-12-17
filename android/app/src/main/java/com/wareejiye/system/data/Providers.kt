package com.wareejiye.system.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Provider numbers: the business's own numbers used to top up the main (receiving/sending) number.
 * Money from a provider is a top-up, not a customer order: no payout, no customer record. It is kept in a top-up log.
 */
object Providers {
    data class Provider(val phone: String, val name: String)
    data class TopUp(val at: String, val phone: String, val amount: Double, val currency: String, val tix: String)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("wareejiye_providers", Context.MODE_PRIVATE)

    /** Compare numbers by their last 9 digits (634xxxxxx = 252634xxxxxx = 0634xxxxxx). */
    fun key(phone: String) = phone.filter { it.isDigit() }.takeLast(9)

    fun all(ctx: Context): List<Provider> = runCatching {
        val a = JSONArray(prefs(ctx).getString("list", "[]"))
        (0 until a.length()).map { a.getJSONObject(it).let { o -> Provider(o.optString("phone"), o.optString("name")) } }
    }.getOrDefault(emptyList())

    fun find(ctx: Context, phone: String): Provider? = key(phone).takeIf { it.length >= 7 }?.let { k -> all(ctx).firstOrNull { key(it.phone) == k } }

    fun save(ctx: Context, list: List<Provider>) {
        val a = JSONArray(); list.forEach { a.put(JSONObject().put("phone", it.phone).put("name", it.name)) }
        prefs(ctx).edit().putString("list", a.toString()).apply()
    }

    /** Adds or replaces (same number) a provider. */
    fun put(ctx: Context, p: Provider, old: Provider? = null) =
        save(ctx, all(ctx).filter { key(it.phone) != key(p.phone) && it != old } + p)

    fun remove(ctx: Context, p: Provider) = save(ctx, all(ctx).filter { key(it.phone) != key(p.phone) })

    fun topUps(ctx: Context): List<TopUp> = runCatching {
        val a = JSONArray(prefs(ctx).getString("topups", "[]"))
        (0 until a.length()).map { a.getJSONObject(it).let { o ->
            TopUp(o.optString("at"), o.optString("phone"), o.optDouble("amount"), o.optString("currency"), o.optString("tix")) } }
    }.getOrDefault(emptyList())

    /** Newest first, last 500 kept. */
    fun recordTopUp(ctx: Context, t: TopUp) {
        val a = JSONArray().put(JSONObject().put("at", t.at).put("phone", t.phone).put("amount", t.amount).put("currency", t.currency).put("tix", t.tix))
        val old = runCatching { JSONArray(prefs(ctx).getString("topups", "[]")) }.getOrDefault(JSONArray())
        for (i in 0 until minOf(old.length(), 499)) a.put(old.get(i))
        prefs(ctx).edit().putString("topups", a.toString()).apply()
    }
}
