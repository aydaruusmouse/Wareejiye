package com.wareejiye.system.data

import android.content.Context
import java.time.Instant

/**
 * Customer referrals: a customer who brings a new customer earns a bonus on their balance
 * the first time the new customer's bundle is delivered. Paid once per referred customer.
 */
object Referrals {
    private const val PREFS = "hage_referrals"
    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun enabled(ctx: Context) = prefs(ctx).getBoolean("enabled", false)
    /** Bonus added to the referrer's balance (same money as payments, e.g. SLSH). */
    fun bonus(ctx: Context) = prefs(ctx).getFloat("bonus", 0f).toDouble()
    fun save(ctx: Context, on: Boolean, bonus: Double) =
        prefs(ctx).edit().putBoolean("enabled", on).putFloat("bonus", bonus.toFloat()).apply()

    fun digits(p: String) = p.filter(Char::isDigit).takeLast(9)

    /** Called after a bundle is delivered. Returns a note for the order's activity, or null. */
    suspend fun onDelivered(ctx: Context, db: HageRoomDatabase, senderPhone: String): String? {
        if (!enabled(ctx)) return null
        val amount = bonus(ctx)
        if (amount <= 0) return null
        val all = db.customerDao().getAll()
        val me = all.firstOrNull { digits(it.phone) == digits(senderPhone) } ?: return null
        if (me.referred_by.isBlank() || me.referral_paid) return null
        val ref = all.firstOrNull { digits(it.phone) == digits(me.referred_by) && it.id != me.id } ?: return null
        if (ref.status.equals("Blocked", true)) return null
        db.customerDao().upsert(me.copy(referral_paid = true))
        val total = ref.balance + amount
        db.customerDao().upsert(ref.copy(balance = total, notes = (ref.notes + "\nReferral bonus ${"%,.0f".format(amount)} for ${me.phone} · ${Instant.now().toString().take(10)}").trim()))
        SmsOut.auto(ctx, db, SmsOut.AUTO_REFERRAL, ref.phone, SmsOut.referralText(me.name?.takeIf { it.isNotBlank() } ?: SmsOut.withZero(me.phone), amount, total))
        return "Referral bonus ${"%,.0f".format(amount)} added to ${ref.phone}'s balance"
    }

    data class Row(val referrer: CustomerEntity?, val phone: String, val referred: List<CustomerEntity>, val earned: Double)

    /** Referrers with the customers they brought, most referrals first. */
    suspend fun report(ctx: Context, db: HageRoomDatabase): List<Row> {
        val all = db.customerDao().getAll()
        val b = bonus(ctx)
        return all.filter { it.referred_by.isNotBlank() }.groupBy { digits(it.referred_by) }.map { (p, list) ->
            Row(all.firstOrNull { digits(it.phone) == p }, p, list, list.count { it.referral_paid } * b)
        }.sortedByDescending { it.referred.size }
    }
}
