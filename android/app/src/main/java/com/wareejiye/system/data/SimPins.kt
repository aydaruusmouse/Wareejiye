package com.wareejiye.system.data

import android.content.Context
import com.wareejiye.system.ussd.SecurePrefs

/**
 * PINs live only in Settings → Money PIN (encrypted SecurePrefs), not on the SIM cards.
 * Money PIN = the sending number (and the only number when one SIM does both).
 * Second PIN = the receiving number, only when it is a different SIM with a different PIN.
 */
object SimPins {
    fun forRoute(ctx: Context, route: SimRouteEntity): String {
        val p = SecurePrefs(ctx)
        p.simPin(route.id).takeIf { it.isNotBlank() }?.let { return it }
        if (Wallets.twoNumbers(ctx) && route.id == Wallets.receiveSimId(ctx) && p.pin.isNotBlank()) return p.pin
        return p.moneyPin.ifBlank { route.sim_pin }
    }

    /** AdminPin for this SIM (merchant), falling back to the old shared AdminPin. */
    fun adminFor(ctx: Context, route: SimRouteEntity): String {
        val p = SecurePrefs(ctx)
        return p.simAdminPin(route.id).ifBlank { p.adminPin }
    }

    /** One-time: move PINs typed on SIM cards into Settings and blank them on the SIMs. */
    suspend fun migrate(ctx: Context, db: HageRoomDatabase) {
        val mig = ctx.getSharedPreferences("hage_migrations", Context.MODE_PRIVATE)
        if (mig.getBoolean("pins_to_settings", false)) return
        val p = SecurePrefs(ctx)
        val routes = db.simRouteDao().getAll()
        routes.firstOrNull { it.enabled && it.sim_pin.isNotBlank() }?.let { if (p.moneyPin.isBlank()) p.moneyPin = it.sim_pin }
        routes.filter { it.sim_pin.isNotBlank() }.forEach { db.simRouteDao().upsert(it.copy(sim_pin = "")) }
        mig.edit().putBoolean("pins_to_settings", true).apply()
    }
}
