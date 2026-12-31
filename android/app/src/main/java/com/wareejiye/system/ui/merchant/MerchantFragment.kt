package com.wareejiye.system.ui.merchant

import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.wareejiye.system.data.merchant.BackendMerchant
import com.wareejiye.system.data.merchant.MerchantApi
import com.google.android.material.tabs.TabLayout
import com.wareejiye.system.databinding.FragmentMerchantBinding
import com.wareejiye.system.databinding.ItemMerchantActivityBinding
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * The merchant wallet, read live from the Telesom Activity Report the SERVER holds: balance and
 * recent transactions as money in (green) or out (red, a payout). Display only — the login lives in
 * the left menu under "Online setting". A coloured badge shows whether the session is Active,
 * Renewing or logged out.
 */
class MerchantFragment : Fragment() {

    private var _b: FragmentMerchantBinding? = null
    private val b get() = _b!!
    private var busy = false
    /** Which leg's report the tabs show: Dollar (money-in) or Shilling (payout). Default = Dollar. */
    private var selectedCur = MerchantApi.USD

    private val GREEN = "#2E7D32"; private val RED = "#C62828"; private val AMBER = "#F57F17"; private val GREY = "#9E9E9E"
    private val timeFmt = DateTimeFormatter.ofPattern("MMM d, HH:mm")

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _b = FragmentMerchantBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        b.btnRefresh.setOnClickListener { load() }
        val ctx = requireContext().applicationContext
        // Tabs: Dollar (position 0) / Shilling (position 1) — each only changes the activity report below.
        // The balance hero stays static (both balances shown), so the tabs don't move it.
        b.tabCurrency.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                selectedCur = if (tab.position == 0) MerchantApi.USD else MerchantApi.SLSH
                load()
            }
            override fun onTabUnselected(tab: TabLayout.Tab) {}
            override fun onTabReselected(tab: TabLayout.Tab) { load() }
        })
        load()
        viewLifecycleOwner.lifecycleScope.launch {
            while (isActive) {
                val st = BackendMerchant.status(ctx)
                if (_b != null) { renderBadge(st); renderHero(st) }
                delay(2000)
            }
        }
    }

    private fun renderBadge(st: BackendMerchant.Status?) {
        val (text, hex) = when {
            st == null || !st.configured -> "Logged out" to GREY
            st.state == "ACTIVE" -> "Active" to GREEN
            st.state == "RENEWING" || st.state == "NEEDS_OTP" -> "Renewing" to AMBER
            else -> "Logged out" to RED
        }
        val c = Color.parseColor(hex)
        b.chipStatus.text = text
        b.chipStatus.setTextColor(c)
        b.chipStatus.backgroundTintList = ColorStateList.valueOf((c and 0x00FFFFFF) or 0x22000000)
    }

    private fun renderHero(st: BackendMerchant.Status?) {
        val balances = st?.balances
        if (balances.isNullOrEmpty()) { b.heroCard.visibility = View.GONE; return }
        // Static balance: always shows BOTH balances. The Dollar/Shilling tabs only
        // change the activity report below, never this card.
        val shilling = balances.firstOrNull { it.symbol.contains("SL", true) || it.symbol.contains("SH", true) }
        val dollar = balances.firstOrNull { it.symbol.contains("$") }
        b.heroCard.visibility = View.VISIBLE
        b.textBalanceLabel.text = "Balance"
        b.textBalanceMain.text = shilling?.let { "${it.symbol}${it.amount}" }
            ?: dollar?.let { "${it.symbol}${it.amount}" } ?: "\u2014"
        if (dollar != null && shilling != null) {
            b.textBalanceSub.visibility = View.VISIBLE
            b.textBalanceSub.text = "Dollar: ${dollar.symbol}${dollar.amount}"
        } else {
            b.textBalanceSub.visibility = View.GONE
        }
    }

    private fun load() {
        val ctx = requireContext().applicationContext
        if (!BackendMerchant.isConfiguredCached(ctx)) {
            b.heroCard.visibility = View.GONE
            b.rowsContainer.removeAllViews()
            showEmpty("Open the menu (\u2630) \u2192 Online setting to connect.")
            return
        }
        if (busy) return
        busy = true
        viewLifecycleOwner.lifecycleScope.launch {
            val today = LocalDate.now(ZoneId.systemDefault())
            val reported = BackendMerchant.report(ctx, today.minusDays(1).toString(), today.toString(), selectedCur)
            busy = false
            if (_b == null) return@launch
            b.rowsContainer.removeAllViews()
            val rows = reported?.second
            when {
                rows == null -> showEmpty("Couldn't read the activity yet — the server may still be connecting.")
                rows.isEmpty() -> showEmpty("No transactions today or yesterday.")
                else -> {
                    b.textEmpty.visibility = View.GONE
                    val sorted = rows.sortedByDescending { it.at }
                    sorted.forEachIndexed { i, r -> b.rowsContainer.addView(activityRow(r, i == sorted.lastIndex)) }
                }
            }
        }
    }

    private fun showEmpty(msg: String) { b.textEmpty.visibility = View.VISIBLE; b.textEmpty.text = msg }

    private fun activityRow(r: BackendMerchant.Row, last: Boolean): View {
        val item = ItemMerchantActivityBinding.inflate(layoutInflater, b.rowsContainer, false)
        val out = r.debit > 0.0
        val amount = if (out) r.debit else r.credit
        val c = Color.parseColor(if (out) RED else GREEN)

        item.accent.backgroundTintList = ColorStateList.valueOf(c)
        item.textName.text = r.counterparty.ifBlank { r.recipient }
        item.textSub.text = r.recipient + "  \u2022  " + formatAt(r.at)
        item.textTix.text = "Tix " + r.tix
        val amtText = if (selectedCur == MerchantApi.USD) "$" + String.format("%.2f", amount) else "SLSH " + trimAmount(amount)
        item.textAmount.text = (if (out) "\u2212 " else "+ ") + amtText
        item.textAmount.setTextColor(c)
        item.textInOut.text = if (out) "OUT" else "IN"
        item.textInOut.setTextColor(c)
        item.textInOut.backgroundTintList = ColorStateList.valueOf((c and 0x00FFFFFF) or 0x22000000)
        item.divider.visibility = if (last) View.GONE else View.VISIBLE
        return item.root
    }

    private fun formatAt(iso: String): String = runCatching {
        Instant.parse(iso).atZone(ZoneId.systemDefault()).toLocalDateTime().format(timeFmt)
    }.getOrElse { iso }

    private fun trimAmount(a: Double): String = if (a == Math.floor(a)) a.toLong().toString() else String.format("%.2f", a)

    override fun onDestroyView() { super.onDestroyView(); _b = null }
}
