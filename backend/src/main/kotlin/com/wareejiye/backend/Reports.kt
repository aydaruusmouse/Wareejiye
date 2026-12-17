package com.wareejiye.backend

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.transaction
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** One KPI for the chosen period and the same-length period just before it. */
@Serializable data class Kpi(val value: Double, val previous: Double)

@Serializable data class SeriesPoint(
    val label: String,
    @SerialName("income_usd") val incomeUsd: Double,
    @SerialName("sales_usd") val salesUsd: Double,
    val transfers: Int,
    val successful: Int,
    @SerialName("new_businesses") val newBusinesses: Int
)

@Serializable data class NamedValue(val name: String, val value: Double, val count: Int = 0)

@Serializable data class BusinessReportRow(
    val id: String, val name: String, val state: String,
    @SerialName("sales_usd") val salesUsd: Double, val transfers: Int, val successful: Int, val failed: Int,
    val customers: Int, @SerialName("success_rate") val successRate: Int,
    @SerialName("paid_usd") val paidUsd: Double, @SerialName("last_sync") val lastSync: String?
)

@Serializable data class Report(
    val from: String, val to: String,
    @SerialName("prev_from") val prevFrom: String, @SerialName("prev_to") val prevTo: String,
    @SerialName("slsh_per_usd") val slshPerUsd: Double,
    val granularity: String,                       // day | month
    val income: Kpi, val payments: Kpi, @SerialName("sales_usd") val salesUsd: Kpi, val transfers: Kpi,
    @SerialName("success_rate") val successRate: Kpi, val customers: Kpi,
    @SerialName("new_businesses") val newBusinesses: Kpi, @SerialName("referral_rewards") val referralRewards: Kpi,
    @SerialName("active_businesses") val activeBusinesses: Int, @SerialName("total_businesses") val totalBusinesses: Int,
    @SerialName("phones_online") val phonesOnline: Int,
    val series: List<SeriesPoint>,
    @SerialName("income_by_method") val incomeByMethod: List<NamedValue>,
    @SerialName("transfers_by_status") val transfersByStatus: List<NamedValue>,
    @SerialName("top_bundles") val topBundles: List<NamedValue>,
    @SerialName("business_states") val businessStates: List<NamedValue>,
    val businesses: List<BusinessReportRow>
)

/**
 * Dashboard and Reports: every figure for [from]..[to] (inclusive, local days), optionally for one business,
 * with the same figures for the period of equal length just before it (for the ▲/▼ change).
 */
object Reports {
    private val zone: ZoneId = ZoneId.systemDefault()
    private fun day(iso: String?): LocalDate? = iso?.let { runCatching { Instant.parse(it).atZone(zone).toLocalDate() }.getOrNull() }

    // A business's per-day roll-up (the server no longer stores individual orders).
    private data class Agg(val business: String, val day: LocalDate, val orders: Int, val successful: Int,
                           val unsuccessful: Int, val salesUsd: Double, val senders: Int)
    private data class Pay(val business: String?, val usd: Double, val method: String, val day: LocalDate)

    fun build(from: LocalDate, to: LocalDate, businessId: String?): Report {
        val rate = Portal.SLSH_PER_USD
        val length = ChronoUnit.DAYS.between(from, to) + 1
        val prevTo = from.minusDays(1)
        val prevFrom = prevTo.minusDays(length - 1)
        val businesses = Portal.businesses()
        return transaction {
            fun usd(amount: Double, currency: String?) =
                if ((currency ?: if (amount >= 100) "SLSH" else "USD") == "SLSH") amount / rate else amount
            // Per-day roll-ups from DailyStats (individual orders are no longer stored on the server).
            val txAll = DailyStats.selectAll().mapNotNull { r ->
                val d = runCatching { LocalDate.parse(r[DailyStats.day]) }.getOrNull() ?: return@mapNotNull null
                if (d.isBefore(prevFrom) || d.isAfter(to)) return@mapNotNull null
                if (businessId != null && r[DailyStats.businessId] != businessId) return@mapNotNull null
                Agg(r[DailyStats.businessId], d, r[DailyStats.orders], r[DailyStats.successful],
                    r[DailyStats.unsuccessful], r[DailyStats.salesUsd], r[DailyStats.activeSenders])
            }
            val payAll = Payments.selectAll().mapNotNull { r ->
                val d = day(r[Payments.paidAt]) ?: return@mapNotNull null
                if (d.isBefore(prevFrom) || d.isAfter(to)) return@mapNotNull null
                val b = r[Payments.businessId] ?: return@mapNotNull null          // unassigned money is not income yet
                if (businessId != null && b != businessId) return@mapNotNull null
                Pay(b, usd(r[Payments.amount], r[Payments.currency]), r[Payments.method], d)
            }
            val rewards = ReferralRewards.selectAll().mapNotNull { r ->
                val d = day(r[ReferralRewards.createdAt]) ?: return@mapNotNull null
                if (businessId != null && r[ReferralRewards.referrerId] != businessId) return@mapNotNull null
                d to r[ReferralRewards.amountUsd]
            }
            val bizList = if (businessId != null) businesses.filter { it.id == businessId } else businesses

            fun inCur(d: LocalDate) = !d.isBefore(from) && !d.isAfter(to)
            fun inPrev(d: LocalDate) = !d.isBefore(prevFrom) && !d.isAfter(prevTo)
            val tx = txAll.filter { inCur(it.day) }; val txP = txAll.filter { inPrev(it.day) }
            val pay = payAll.filter { inCur(it.day) }; val payP = payAll.filter { inPrev(it.day) }
            fun ok(l: List<Agg>) = l.sumOf { it.successful }
            fun bad(l: List<Agg>) = l.sumOf { it.unsuccessful }
            fun rateOf(l: List<Agg>) = (ok(l) + bad(l)).let { if (it == 0) 0.0 else ok(l) * 100.0 / it }
            fun sales(l: List<Agg>) = l.sumOf { it.salesUsd }
            fun transfers(l: List<Agg>) = l.sumOf { it.orders }
            fun senders(l: List<Agg>) = l.sumOf { it.senders }
            fun newBiz(p: (LocalDate) -> Boolean) = bizList.count { b -> day(b.createdAt)?.let(p) == true }

            val monthly = length > 62
            val buckets: List<Pair<String, (LocalDate) -> Boolean>> = if (monthly) {
                generateSequence(from.withDayOfMonth(1)) { it.plusMonths(1) }.takeWhile { !it.isAfter(to) }.map { m ->
                    m.toString().take(7) to { d: LocalDate -> d.year == m.year && d.month == m.month }
                }.toList()
            } else {
                generateSequence(from) { it.plusDays(1) }.takeWhile { !it.isAfter(to) }.map { d0 -> d0.toString() to { d: LocalDate -> d == d0 } }.toList()
            }
            val series = buckets.map { (label, f) ->
                val t = tx.filter { f(it.day) }
                SeriesPoint(label, pay.filter { f(it.day) }.sumOf { it.usd }, sales(t), transfers(t), ok(t), newBiz(f))
            }
            val names = businesses.associateBy { it.id }
            val rows = bizList.map { b ->
                val t = tx.filter { it.business == b.id }
                BusinessReportRow(b.id, b.name, b.state, sales(t), transfers(t), ok(t), bad(t), senders(t),
                    rateOf(t).toInt(), pay.filter { it.business == b.id }.sumOf { it.usd }, b.lastSync)
            }.sortedWith(compareByDescending<BusinessReportRow> { it.salesUsd }.thenByDescending { it.transfers })

            Report(
                from.toString(), to.toString(), prevFrom.toString(), prevTo.toString(), rate, if (monthly) "month" else "day",
                income = Kpi(pay.sumOf { it.usd }, payP.sumOf { it.usd }),
                payments = Kpi(pay.size.toDouble(), payP.size.toDouble()),
                salesUsd = Kpi(sales(tx), sales(txP)),
                transfers = Kpi(transfers(tx).toDouble(), transfers(txP).toDouble()),
                successRate = Kpi(rateOf(tx), rateOf(txP)),
                customers = Kpi(senders(tx).toDouble(), senders(txP).toDouble()),
                newBusinesses = Kpi(newBiz(::inCur).toDouble(), newBiz(::inPrev).toDouble()),
                referralRewards = Kpi(rewards.filter { inCur(it.first) }.sumOf { it.second }, rewards.filter { inPrev(it.first) }.sumOf { it.second }),
                activeBusinesses = bizList.count { it.state == "active" || it.state == "expiring" || it.state == "grace" },
                totalBusinesses = bizList.size,
                phonesOnline = bizList.count { it.online },
                series = series,
                incomeByMethod = pay.groupBy { it.method.ifBlank { "Other" } }.map { (k, v) -> NamedValue(k, v.sumOf { it.usd }, v.size) }.sortedByDescending { it.value },
                transfersByStatus = listOf(
                    NamedValue("Successful", ok(tx).toDouble(), ok(tx)),
                    NamedValue("Unsuccessful", bad(tx).toDouble(), bad(tx))
                ).filter { it.count > 0 },
                // Order-size breakdown needs individual orders, which are no longer stored.
                topBundles = emptyList(),
                businessStates = bizList.groupBy { it.state }.map { (k, v) -> NamedValue(k, v.size.toDouble(), v.size) },
                businesses = rows.also { _ -> names.size }
            )
        }
    }
}
