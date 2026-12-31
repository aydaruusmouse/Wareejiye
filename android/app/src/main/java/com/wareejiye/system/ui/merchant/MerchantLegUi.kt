package com.wareejiye.system.ui.merchant

import android.widget.TextView
import com.wareejiye.system.data.merchant.BackendMerchant

/**
 * Fills a two-leg status strip — Payout (Shilling) and Money-in (Dollar) — from one merchant [Status],
 * so both the Merchant page and the Online-setting screen show each leg's online/offline at a glance.
 */
object MerchantLegUi {
    private const val GREEN = 0xFF2E7D32.toInt()
    private const val AMBER = 0xFFF57F17.toInt()
    private const val GREY = 0xFF9E9E9E.toInt()

    private fun color(state: String) = when (state) {
        "ACTIVE" -> GREEN
        "NEEDS_OTP", "RENEWING", "NEEDS_LOGIN" -> AMBER
        else -> GREY
    }

    private fun label(state: String) = when (state) {
        "ACTIVE" -> "\u25CF Online"
        "NEEDS_OTP" -> "\u25CF Waiting code"
        "RENEWING" -> "\u25CF Signing in"
        "NEEDS_LOGIN" -> "\u25CF Logging in"
        else -> "\u25CF Offline"
    }

    private fun balance(st: BackendMerchant.Status, dollar: Boolean): String {
        val b = st.balances.firstOrNull {
            if (dollar) it.symbol.contains("$") else (it.symbol.contains("SL", true) || it.symbol.contains("SH", true))
        } ?: return "\u2014"
        return "${b.symbol}${b.amount}"
    }

    fun render(st: BackendMerchant.Status?, payoutState: TextView, payoutBal: TextView, moneyState: TextView, moneyBal: TextView) {
        if (st == null || !st.configured) {
            listOf(payoutState, moneyState).forEach { it.text = label("OFF"); it.setTextColor(GREY) }
            payoutBal.text = "\u2014"; moneyBal.text = "\u2014"
            return
        }
        // Payout = the shilling (primary) leg; Money-in = the dollar leg, Off in SMS-only mode.
        payoutState.text = label(st.state); payoutState.setTextColor(color(st.state))
        payoutBal.text = balance(st, dollar = false)
        val inState = if (st.inSource == "SMS") "OFF" else st.inState
        moneyState.text = label(inState); moneyState.setTextColor(color(inState))
        moneyBal.text = if (st.inSource == "SMS") "\u2014" else balance(st, dollar = true)
    }
}
