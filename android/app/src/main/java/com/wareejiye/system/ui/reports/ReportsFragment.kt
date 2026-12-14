package com.wareejiye.system.ui.reports

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.core.content.ContextCompat
import androidx.core.widget.NestedScrollView
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.wareejiye.system.HageApplication
import com.wareejiye.system.R
import com.wareejiye.system.data.HageRepository
import com.wareejiye.system.data.TransactionEntity
import com.wareejiye.system.ui.common.Cards
import com.wareejiye.system.ui.formatMoney
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Reports (7.9): sales volume, profit, success rate and per-service breakdown for a chosen period. */
class ReportsFragment : Fragment() {
    private enum class Period(val label: String, val days: Long?) {
        TODAY("Today", 0), WEEK("7 days", 6), MONTH("30 days", 29), ALL("All time", null)
    }

    private lateinit var repo: HageRepository
    private lateinit var content: LinearLayout
    private var period = Period.TODAY

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val ctx = requireContext()
        val pad = Cards.px(ctx, R.dimen.space_lg)
        val column = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, pad * 3)
        }
        val chips = ChipGroup(ctx).apply { isSingleSelection = true; isSelectionRequired = true }
        Period.values().forEach { p ->
            chips.addView(Chip(ctx).apply {
                text = p.label
                isCheckable = true
                isChecked = p == period
                setOnClickListener { period = p; reload() }
            })
        }
        column.addView(chips)
        content = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        column.addView(content)
        return NestedScrollView(ctx).apply {
            setBackgroundColor(ContextCompat.getColor(ctx, R.color.hage_bg))
            addView(column)
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        repo = HageRepository((requireActivity().application as HageApplication).db)
        reload()
    }

    private fun reload() {
        viewLifecycleOwner.lifecycleScope.launch {
            val calc = com.wareejiye.system.data.Profit.Calculator(requireContext(), repo.allPrices())
            render(repo.allTransactions().filter { inPeriod(it) }, calc)
        }
    }

    /** Same report as before; shilling payments are converted to USD with the exchange rate from Settings. */
    private fun render(txs: List<TransactionEntity>, calc: com.wareejiye.system.data.Profit.Calculator) {
        val ctx = requireContext()
        content.removeAllViews()
        fun usd(t: TransactionEntity) = calc.toUsd(t.price, t.currency)

        // Paid = money actually received; unpaid pre-orders never brought money in.
        val paid = txs.filter { it.status != "PreOrder" && it.status != "TimedOut" && it.status != "Cancelled" }
        val delivered = txs.filter { it.status == "Successful" || it.status == "Transferred" }
        val failed = txs.count { it.status == "Unsuccessful" }
        val finished = delivered.size + failed
        val successRate = if (finished == 0) "—" else "${delivered.size * 100 / finished}%"

        content.addView(Cards.section(ctx, "SUMMARY · ${period.label.uppercase()}"))
        content.addView(Cards.card(ctx) {
            addView(Cards.statRow(ctx, "Orders", txs.size.toString()))
            addView(Cards.statRow(ctx, "Customers served", paid.map { it.sender }.distinct().size.toString()))
            addView(Cards.statRow(ctx, "Sales in USD (paid)", formatMoney(paid.filter { it.currency != "SLSH" }.sumOf { it.price })))
            addView(Cards.statRow(ctx, "Sales in SLSH (paid)", com.wareejiye.system.ui.formatSlsh(paid.filter { it.currency == "SLSH" }.sumOf { it.price })))
            addView(Cards.statRow(ctx, "Delivered in USD", formatMoney(delivered.filter { it.currency != "SLSH" }.sumOf { it.price })))
            addView(Cards.statRow(ctx, "Delivered in SLSH", com.wareejiye.system.ui.formatSlsh(delivered.filter { it.currency == "SLSH" }.sumOf { it.price })))
            addView(Cards.statRow(ctx, "Bundle cost", formatMoney(delivered.sumOf { it.data })))
            addView(Cards.statRow(ctx, "Profit (delivered)", formatMoney(delivered.sumOf { usd(it) - it.data }), R.color.status_success))
            addView(Cards.statRow(ctx, "Success rate", successRate, if (failed > 0) R.color.status_failed else R.color.status_success))
            addView(Cards.muted(ctx, "SLSH payments converted at " + "%,.0f".format(com.wareejiye.system.data.Profit.slshPerUsd(ctx)) + " SLSH = $1"))
        })

        content.addView(Cards.section(ctx, "BY STATUS"))
        content.addView(Cards.card(ctx) {
            val byStatus = txs.groupingBy { it.status }.eachCount()
            if (byStatus.isEmpty()) addView(Cards.empty(ctx, "No orders in this period."))
            listOf("Successful", "Transferred", "Unsuccessful", "Processing", "Pending", "Invalid", "Scheduled", "PreOrder", "Blocked", "Cancelled", "TimedOut")
                .filter { (byStatus[it] ?: 0) > 0 }
                .forEach { st ->
                    addView(LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL
                        setPadding(0, 6, 0, 6)
                        addView(Cards.chip(ctx, st, st).apply {
                            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        })
                        addView(Cards.body(ctx, byStatus[st].toString()))
                    })
                }
        })

        content.addView(Cards.section(ctx, "BY SERVICE"))
        val byService = delivered.groupBy { it.service.ifBlank { "Unassigned" } }
            .toList().sortedByDescending { (_, list) -> list.sumOf { usd(it) } }
        if (byService.isEmpty()) {
            content.addView(Cards.empty(ctx, "No delivered bundles in this period."))
        }
        byService.forEach { (service, list) ->
            content.addView(Cards.card(ctx) {
                addView(Cards.headerRow(ctx, service, "${list.size} sent", "Successful"))
                addView(Cards.statRow(ctx, "Sales USD", formatMoney(list.filter { it.currency != "SLSH" }.sumOf { it.price })))
                addView(Cards.statRow(ctx, "Sales SLSH", com.wareejiye.system.ui.formatSlsh(list.filter { it.currency == "SLSH" }.sumOf { it.price })))
                addView(Cards.statRow(ctx, "Profit", formatMoney(list.sumOf { usd(it) - it.data }), R.color.status_success))
                val failedHere = txs.count { it.service == service && it.status == "Unsuccessful" }
                if (failedHere > 0) addView(Cards.statRow(ctx, "Failed", failedHere.toString(), R.color.status_failed))
            })
        }
    }

    private fun inPeriod(tx: TransactionEntity): Boolean {
        val days = period.days ?: return true
        val date = runCatching { Instant.parse(tx.created_at).atZone(ZoneId.systemDefault()).toLocalDate() }.getOrNull()
            ?: return false
        return !date.isBefore(LocalDate.now().minusDays(days))
    }
}
