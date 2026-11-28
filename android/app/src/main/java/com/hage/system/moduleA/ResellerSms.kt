package com.hage.system.moduleA

import android.util.Log
import com.hage.system.data.HageRoomDatabase
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Somtel SMS on the reseller SIM:
 *  - "2. Reseller: $1.05 - Active" (SOMTEL / *999#) → saved as that SIM route's balance.
 *  - "Adeegga CASRI BUNDLE $0.12 ayaad u furtay Numberka 654784048" (134) → confirms the transfer.
 */
object ResellerSms {
    private const val TAG = "HageResellerSms"
    private val RESELLER = Regex("""Reseller\s*:\s*\$?\s*([\d,]+(?:\.\d+)?)""", RegexOption.IGNORE_CASE)
    private val LAMBAR = Regex("""Lambar\s*:\s*(\d{6,})""", RegexOption.IGNORE_CASE)
    private val CONFIRM = Regex("""\$?\s*([\d.]+)\s+ayaad\s+u\s+furtay\s+Numberka\s+(\d{6,})""", RegexOption.IGNORE_CASE)

    fun balance(text: String): Double? =
        RESELLER.find(text)?.groupValues?.get(1)?.replace(",", "")?.toDoubleOrNull()

    /** True when the SMS was a Somtel reseller message and has been handled. */
    suspend fun handle(db: HageRoomDatabase, from: String, body: String, subId: Int): Boolean {
        balance(body)?.let { amount ->
            val routes = db.simRouteDao().getAll()
            val lambar = LAMBAR.find(body)?.groupValues?.get(1)
            val route = routes.firstOrNull { lambar != null && it.sim_no.takeLast(9) == lambar.takeLast(9) }
                ?: routes.firstOrNull { subId >= 0 && it.subscription_id == subId }
            if (route != null) {
                db.simRouteDao().update(route.copy(balance = amount))
                Log.i(TAG, "Reseller balance for SIM ${route.sim_no} = $amount (from $from)")
            } else {
                Log.w(TAG, "Reseller balance $amount but no SIM route matches (lambar=$lambar sub=$subId)")
            }
            return true
        }
        CONFIRM.find(body)?.let { m ->
            val recharge = m.groupValues[2]
            val since = Instant.now().minus(60, ChronoUnit.MINUTES).toString()
            val tx = db.transactionDao().getAll()
                .filter { it.recharge.takeLast(9) == recharge.takeLast(9) && it.created_at >= since.take(10) }
                .filter { it.status == "Unsuccessful" || it.status == "Processing" }
                .maxByOrNull { it.created_at }
            if (tx != null) {
                db.transactionDao().upsert(
                    tx.copy(status = "Successful", failure_reason = null, process_time = Instant.now().toString())
                )
                Log.i(TAG, "Transaction ${tx.id} confirmed Successful by SMS from $from")
            }
            return true
        }
        return false
    }
}
