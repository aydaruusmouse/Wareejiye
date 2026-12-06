package com.hage.system.data

import android.content.Context
import com.hage.system.ussd.SecurePrefs

/**
 * SIM PINs live only in Settings → Security (encrypted SecurePrefs), not on the SIM cards:
 * Reseller PIN = data SIM (Somtel, sends bundles); Money PIN = Telesom wallet SIM (ZAAD refunds).
 */
object SimPins {
    fun forRoute(ctx: Context, route: SimRouteEntity): String {
        val p = SecurePrefs(ctx)
        return if (route.network.equals("Telesom", true)) p.moneyPin.ifBlank { route.sim_pin }
        else route.sim_pin.ifBlank { p.pin }
    }

    /** One-time: move PINs typed on SIM cards into Settings and blank them on the SIMs. */
    suspend fun migrate(ctx: Context, db: HageRoomDatabase) {
        val mig = ctx.getSharedPreferences("hage_migrations", Context.MODE_PRIVATE)
        if (mig.getBoolean("pins_to_settings", false)) return
        val p = SecurePrefs(ctx)
        val routes = db.simRouteDao().getAll()
        routes.firstOrNull { it.enabled && it.network.equals("Telesom", true) && it.sim_pin.isNotBlank() }
            ?.let { if (p.moneyPin.isBlank()) p.moneyPin = it.sim_pin }
        routes.firstOrNull { it.enabled && !it.network.equals("Telesom", true) && it.sim_pin.isNotBlank() }
            ?.let { p.pin = it.sim_pin }   // the SIM's PIN was used before the service PIN, keep that
        routes.filter { it.sim_pin.isNotBlank() }.forEach { db.simRouteDao().upsert(it.copy(sim_pin = "")) }
        mig.edit().putBoolean("pins_to_settings", true).apply()
    }
}
