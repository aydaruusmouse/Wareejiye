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
    /** Paying a recipient that is itself a merchant (their money came from a merchant account): uses the
     *  "pay a merchant" USSD *205*{RECIPIENT}*{AMOUNT}*{ADMINPIN}# instead of a send to a normal number. */
    const val PAY_MERCHANT = "paymerchant"
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("wareejiye_wallets", Context.MODE_PRIVATE)

    fun label(type: String) = when (type) {
        MERCHANT -> "Merchant"
        PAY_MERCHANT -> "Pay a merchant"
        else -> "Normal number"
    }

    fun receiveSimId(ctx: Context) = prefs(ctx).getString("receive_sim", "").orEmpty()
    fun sendSimId(ctx: Context) = prefs(ctx).getString("send_sim", "").orEmpty()
    fun receiveType(ctx: Context) = prefs(ctx).getString("receive_type", MERCHANT) ?: MERCHANT
    fun sendType(ctx: Context) = prefs(ctx).getString("send_type", MERCHANT) ?: MERCHANT

    fun save(ctx: Context, receiveSim: String, receiveType: String, sendSim: String, sendType: String) =
        prefs(ctx).edit().putString("receive_sim", receiveSim).putString("receive_type", receiveType)
            .putString("send_sim", sendSim).putString("send_type", sendType).apply()

    /** True when receiving and sending are different SIMs (each can have its own PIN). */
    fun twoNumbers(ctx: Context) = receiveSimId(ctx).isNotBlank() && sendSimId(ctx).isNotBlank() && receiveSimId(ctx) != sendSimId(ctx)

    private fun pick(routes: List<SimRouteEntity>, id: String) = routes.firstOrNull { it.id == id }
        ?: routes.firstOrNull { it.network.equals("Telesom", true) } ?: routes.firstOrNull()

    suspend fun sendRoute(ctx: Context, db: HageRoomDatabase) = pick(db.simRouteDao().getEnabled().filter { Exchange.usable(it.network) }, sendSimId(ctx))
    suspend fun receiveRoute(ctx: Context, db: HageRoomDatabase) = pick(db.simRouteDao().getEnabled().filter { Exchange.usable(it.network) }, receiveSimId(ctx))

    /** Normal number or merchant, for the SIM [simId] (sending role wins when one SIM does both). */
    /** This SIM's type (Merchant / Normal number), set on the SIM form. Old SIMs fall back to their role's type. */
    fun typeOf(ctx: Context, simId: String): String = prefs(ctx).getString("type_$simId", null) ?: when (simId) {
        sendSimId(ctx) -> sendType(ctx)
        receiveSimId(ctx) -> receiveType(ctx)
        else -> MERCHANT
    }
    fun setType(ctx: Context, simId: String, type: String) = prefs(ctx).edit().putString("type_$simId", type).apply()

    const val ROLE_RECEIVER = "Receiver"
    const val ROLE_SENDER = "Sender"
    const val ROLE_BOTH = "Both"
    const val ROLE_NONE = "Not used"
    val ROLES = listOf(ROLE_RECEIVER, ROLE_SENDER, ROLE_BOTH)
    fun receives(role: String) = role == ROLE_RECEIVER || role == ROLE_BOTH
    fun sends(role: String) = role == ROLE_SENDER || role == ROLE_BOTH

    /** A SIM's role from its saved Service; old SIMs (service "Money", …) use the current numbers. */
    fun roleOf(ctx: Context, sim: SimRouteEntity): String = when {
        sim.service in ROLES || sim.service == ROLE_NONE -> sim.service
        receiveSimId(ctx) == sim.id && sendSimId(ctx) == sim.id -> ROLE_BOTH
        receiveSimId(ctx) == sim.id -> ROLE_RECEIVER
        sendSimId(ctx) == sim.id -> ROLE_SENDER
        else -> ROLE_NONE
    }

    /**
     * The SIM table decides: receiving number = the SIM with Receiver/Both, sending number = the SIM with Sender/Both
     * ([prefer] wins when several have the role), each with that SIM's own type.
     */
    suspend fun syncFromSims(ctx: Context, db: HageRoomDatabase, prefer: String = "") {
        val sims = db.simRouteDao().getAll().filter { it.enabled && Exchange.usable(it.network) }
        fun pickFor(test: (String) -> Boolean) = sims.filter { test(roleOf(ctx, it)) }.let { l -> l.firstOrNull { it.id == prefer } ?: l.firstOrNull() }
        val r = pickFor(::receives); val s = pickFor(::sends)
        save(ctx, r?.id.orEmpty(), r?.let { typeOf(ctx, it.id) } ?: receiveType(ctx), s?.id.orEmpty(), s?.let { typeOf(ctx, it.id) } ?: sendType(ctx))
    }
}
