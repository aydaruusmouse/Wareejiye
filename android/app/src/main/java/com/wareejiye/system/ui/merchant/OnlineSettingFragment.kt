package com.wareejiye.system.ui.merchant

import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.wareejiye.system.data.merchant.BackendMerchant
import com.wareejiye.system.data.merchant.MerchantApi
import com.wareejiye.system.databinding.FragmentOnlineSettingBinding
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * "Online setting": the mymerchant (Telesom) portal login. Saved once to the Wareejiye SERVER, which
 * then holds the session, signs in, and renews it on its own; this phone only enters the login and
 * relays the OTP SMS. The money-in mode (SMS only / Verified / Full) can be picked here by tapping it
 * (the admin grants this screen per business); the choice is pushed to the server. Not the Wareejiye account.
 */
class OnlineSettingFragment : Fragment() {

    private var _b: FragmentOnlineSettingBinding? = null
    private val b get() = _b!!
    private val wallets = listOf("Shilling" to MerchantApi.SLSH, "Dollar" to MerchantApi.USD)
    private var busy = false

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _b = FragmentOnlineSettingBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val ctx = requireContext().applicationContext
        b.inputCurrency.setAdapter(ArrayAdapter(requireContext(), android.R.layout.simple_spinner_dropdown_item, wallets.map { it.first }))
        b.inputCurrency.setText("Shilling", false)
        b.inputUsername.setText(BackendMerchant.cachedUsername(requireContext()))
        b.btnConnect.text = if (BackendMerchant.isConfiguredCached(requireContext())) "Reconnect" else "Save & connect"
        if (BackendMerchant.isConfiguredCached(requireContext())) runCatching { b.inputPassword.hint = "Leave blank to reconnect with the saved login" }
        b.btnConnect.setOnClickListener { onConnectClicked() }
        showMode(BackendMerchant.inSourceCached(requireContext()))
        b.textMode.setOnClickListener { pickMode() }

        // One status read to set the currency; then a light loop for the badge + the relayed OTP.
        viewLifecycleOwner.lifecycleScope.launch {
            BackendMerchant.status(ctx)?.let { st ->
                _b?.inputCurrency?.setText(wallets.firstOrNull { it.second == st.currency }?.first ?: "Shilling", false)
            }
            while (isActive) {
                renderStatus(BackendMerchant.status(ctx))
                _b?.inputOtp?.setText(BackendMerchant.lastOtp ?: "")
                delay(1500)
            }
        }
    }

    /** The money-in mode — tap to change between SMS / Verified / Full (when the admin has granted it). */
    private fun showMode(src: String) {
        _b?.textMode?.text = "Money in: ${modeLabel(src)}  ▾"
    }

    private fun modeLabel(src: String) = when (src) {
        "SMS" -> "SMS only"
        "MERCHANT" -> "Full — report only"
        else -> "Verified — SMS + report"
    }

    /** Let the operator pick the money-in mode on the phone. setInSource stamps the online-since watermark
     *  (so Verified/Full never back-fill past receipts) and pushes the choice to the server. */
    private fun pickMode() {
        if (busy) return
        val ctx = requireContext().applicationContext
        val current = BackendMerchant.inSourceCached(requireContext())
        // Only the modes the admin allows this business to pick (the current one is always kept visible).
        val allowed = com.wareejiye.system.data.Exchange.allowedModes(requireContext())
        fun token(src: String) = when (src) { "MERCHANT" -> "FULL"; "BOTH" -> "VERIFIED"; else -> "SMS" }
        val sources = arrayOf("SMS", "BOTH", "MERCHANT").filter { token(it) in allowed || it == current }.toTypedArray()
        val labels = sources.map { modeLabel(it) }.toTypedArray()
        val checked = sources.indexOf(current).coerceAtLeast(0)
        androidx.appcompat.app.AlertDialog.Builder(requireContext())
            .setTitle("Money in")
            .setSingleChoiceItems(labels, checked) { dlg, which ->
                dlg.dismiss()
                val src = sources[which]
                if (src == current) return@setSingleChoiceItems
                showMode(src)   // optimistic; the status loop confirms
                viewLifecycleOwner.lifecycleScope.launch {
                    val st = BackendMerchant.setInSource(ctx, src)
                    if (st == null) { setChip("Not saved", "#C62828"); _b?.textMerchant?.text = "Couldn't reach the server — try again" }
                    else renderStatus(st)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun renderStatus(st: BackendMerchant.Status?) {
        if (st != null) showMode(st.inSource)
        MerchantLegUi.render(st, b.legPayoutState, b.legPayoutBal, b.legMoneyState, b.legMoneyBal)
        if (st == null) { setChip("Offline", "#9E9E9E"); b.textMerchant.text = "Can't reach the server — check the connection"; return }
        if (!st.configured) { setChip("Offline", "#9E9E9E"); b.textMerchant.text = "No login saved yet"; return }
        if (st.inSource == "SMS") { setChip("SMS only", "#9E9E9E"); b.textMerchant.text = "Running on SMS + USSD — no portal session"; return }

        // Session = Live only when every needed leg is Active; Connecting while any is signing in.
        val needDollar = st.inSource != "SMS"
        val live = st.state == "ACTIVE" && (!needDollar || st.inState == "ACTIVE")
        val connecting = listOf(st.state, st.inState).any { it == "RENEWING" || it == "NEEDS_OTP" || it == "NEEDS_LOGIN" }
        when {
            live -> setChip("● Live", "#2E7D32")
            connecting -> setChip("Connecting…", "#F57F17")
            else -> setChip("Offline", "#C62828")
        }
        // Detail: the payout (shilling) leg, then the dollar-in leg, so both are visible.
        val name = when (st.state) {
            "ACTIVE" -> st.merchantName
            "NEEDS_OTP" -> "Waiting for the code…"
            "RENEWING" -> "Signing in…"
            else -> st.lastError ?: ""
        }
        val inLabel = when (st.inState) {
            "ACTIVE" -> "Dollar ✓"
            "NEEDS_OTP" -> "Dollar: waiting for code"
            "RENEWING" -> "Dollar: signing in…"
            "OFF" -> ""
            else -> "Dollar: logged out"
        }
        b.textMerchant.text = listOf(name, inLabel).filter { it.isNotBlank() }.joinToString(" · ")
    }

    private fun setChip(text: String, hex: String) {
        val c = Color.parseColor(hex)
        b.chipStatus.text = text
        b.chipStatus.setTextColor(c)
        b.chipStatus.backgroundTintList = ColorStateList.valueOf((c and 0x00FFFFFF) or 0x22000000)
    }

    /** A saved login with no new password typed → reconnect from the server's stored credentials (no
     *  re-entry); otherwise the operator is saving/changing the login, so send it. */
    private fun onConnectClicked() {
        val configured = BackendMerchant.isConfiguredCached(requireContext())
        if (configured && b.inputPassword.text.toString().isBlank()) reconnectSaved() else saveAndConnect()
    }

    /** Ask the server to sign in again with the login it already holds — the phone relays only the OTP. */
    private fun reconnectSaved() {
        if (busy) return
        busy = true; b.btnConnect.isEnabled = false
        setChip("Connecting\u2026", "#F57F17"); b.textMerchant.text = "Signing in with the saved login\u2026 relay the code when it arrives"
        val ctx = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            val st = BackendMerchant.reconnect(ctx)
            busy = false; _b?.btnConnect?.isEnabled = true
            if (st == null) { setChip("Offline", "#C62828"); _b?.textMerchant?.text = "Couldn't reach the server \u2014 check the connection and try again" }
            else renderStatus(st)
        }
    }

    private fun saveAndConnect() {
        if (busy) return
        val u = b.inputUsername.text.toString().trim()
        val pass = b.inputPassword.text.toString()
        if (u.isBlank() || pass.isBlank()) { setChip("Enter login", "#C62828"); b.textMerchant.text = "Username and password needed"; return }
        val cur = wallets.firstOrNull { it.first == b.inputCurrency.text.toString() }?.second ?: MerchantApi.SLSH
        b.inputPassword.setText(""); b.inputOtp.setText("")
        busy = true; b.btnConnect.isEnabled = false; b.btnConnect.text = "Reconnect"
        val ctx = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            // Mode is set in the portal; keep whatever it currently is (default Both for a first setup).
            val src = BackendMerchant.inSourceCached(ctx)
            val st = BackendMerchant.saveCreds(ctx, u, pass, cur, src)   // server logs in; the phone relays the OTP
            busy = false; _b?.btnConnect?.isEnabled = true
            if (st == null) { setChip("Not saved", "#C62828"); b.textMerchant.text = "Couldn't reach the server — check the connection and try again" }
            else renderStatus(st)
        }
    }

    override fun onDestroyView() { super.onDestroyView(); _b = null }
}
