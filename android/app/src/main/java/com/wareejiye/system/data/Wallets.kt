package com.wareejiye.system.data

import android.content.Context

/**
 * The business's ZAAD numbers. One number can do everything, or two numbers split the work:
 * the receiving number gets the customers' money (and refunds it), the sending number pays the exchange out.
 * Each is either a normal number or a merchant — they use different USSD steps (Settings → Exchange).
 */
object Wallets {
    const val NUMBER = "number"
    const val MERCHANT = "merchant"
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("wareejiye_wallets", Context.MODE_PRIVATE)

    fun label(type: String) = if (type == MERCHANT) "Merchant" else "Normal number"

    fun receiveSimId(ctx: Context) = prefs(ctx).getString("receive_sim", "").orEmpty()
    fun sendSimId(ctx: Context) = prefs(ctx).getString("send_sim", "").orEmpty()
    fun receiveType(ctx: Context) = prefs(ctx).getString("receive_type", NUMBER) ?: NUMBER
    fun sendType(ctx: Context) = prefs(ctx).getString("send_type", NUMBER) ?: NUMBER

    fun save(ctx: Context, receiveSim: String, receiveType: String, sendSim: String, sendType: String) =
        prefs(ctx).edit().putString("receive_sim", receiveSim).putString("receive_type", receiveType)
            .putString("send_sim", sendSim).putString("send_type", sendType).apply()

    /** True when receiving and sending are different SIMs (each can have its own PIN). */
    fun twoNumbers(ctx: Context) = receiveSimId(ctx).isNotBlank() && sendSimId(ctx).isNotBlank() && receiveSimId(ctx) != sendSimId(ctx)

    private fun pick(routes: List<SimRouteEntity>, id: String) = routes.firstOrNull { it.id == id }
        ?: routes.firstOrNull { it.network.equals("Telesom", true) } ?: routes.firstOrNull()

    suspend fun sendRoute(ctx: Context, db: HageRoomDatabase) = pick(db.simRouteDao().getEnabled(), sendSimId(ctx))
    suspend fun receiveRoute(ctx: Context, db: HageRoomDatabase) = pick(db.simRouteDao().getEnabled(), receiveSimId(ctx))

    /** Normal number or merchant, for the SIM [simId] (sending role wins when one SIM does both). */
    fun typeOf(ctx: Context, simId: String): String = when (simId) {
        sendSimId(ctx) -> sendType(ctx)
        receiveSimId(ctx) -> receiveType(ctx)
        else -> sendType(ctx)
    }
}
