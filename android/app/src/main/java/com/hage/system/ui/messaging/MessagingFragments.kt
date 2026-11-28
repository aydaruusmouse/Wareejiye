package com.hage.system.ui.messaging

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.telephony.SmsManager
import android.text.InputType
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.widget.NestedScrollView
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.tabs.TabLayoutMediator
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.hage.system.HageApplication
import com.hage.system.R
import com.hage.system.data.HOLD_AWAITING_ASSIGNMENT
import com.hage.system.data.HageRepository
import com.hage.system.data.SmsMessageEntity
import com.hage.system.databinding.FragmentHubBinding
import com.hage.system.ui.HubPagerAdapter
import com.hage.system.ui.common.Cards
import com.hage.system.ui.formatMoney
import com.hage.system.ui.formatTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Messaging (7.8): SMS stream, broadcast Updates, and operator Business Alerts. */
class MessagingHubFragment : Fragment(R.layout.fragment_hub) {
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val binding = FragmentHubBinding.bind(view)
        val tabs = listOf("SMS", "Updates", "Business Alerts")
        binding.viewPager.adapter = HubPagerAdapter(this, listOf(SmsFragment(), UpdatesFragment(), BusinessAlertsFragment()))
        TabLayoutMediator(binding.tabLayout, binding.viewPager) { tab, pos -> tab.text = tabs[pos] }.attach()
    }
}

/** Base for the code-built list screens: a scrolling column refreshed every few seconds. */
abstract class LiveListFragment : Fragment() {
    protected lateinit var repo: HageRepository
    protected lateinit var list: LinearLayout

    open val hasFab = false

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val ctx = requireContext()
        val pad = Cards.px(ctx, R.dimen.space_lg)
        list = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, pad * 5)
        }
        val scroll = NestedScrollView(ctx).apply {
            setBackgroundColor(ContextCompat.getColor(ctx, R.color.hage_bg))
            clipToPadding = false
            addView(list)
        }
        if (!hasFab) return scroll
        val host = inflater.inflate(R.layout.layout_fab_host, container, false)
        host.findViewById<ViewGroup>(R.id.contentContainer).addView(scroll)
        host.findViewById<FloatingActionButton>(R.id.fab).setOnClickListener { onFab() }
        return host
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        repo = HageRepository((requireActivity().application as HageApplication).db)
        viewLifecycleOwner.lifecycleScope.launch {
            while (isActive) {
                render()
                delay(5000)
            }
        }
    }

    protected fun reload() {
        viewLifecycleOwner.lifecycleScope.launch { render() }
    }

    protected abstract suspend fun render()
    protected open fun onFab() {}
}

/** Every SMS the app has stored: payment notifications, Provider B balance/confirmation SMS and broadcasts. */
class SmsFragment : LiveListFragment() {
    override suspend fun render() {
        val ctx = context ?: return
        val messages = repo.allSms().filter { it.direction != "broadcast" }.take(200)
        list.removeAllViews()
        list.addView(Cards.section(ctx, "SMS (${messages.size})"))
        if (messages.isEmpty()) {
            list.addView(Cards.empty(ctx, "No SMS received yet."))
            return
        }
        messages.forEach { list.addView(smsCard(it)) }
    }

    private fun smsCard(sms: SmsMessageEntity) = Cards.card(requireContext()) {
        val ctx = context
        val side = if (sms.sim_type == "provider_b") "Provider B SIM" else "Provider A SIM"
        addView(Cards.headerRow(ctx, sms.phone, if (sms.direction == "inbound") side else sms.direction, if (sms.sim_type == "provider_b") "Processing" else "Scheduled"))
        addView(Cards.body(ctx, sms.body).apply { setPadding(0, 8, 0, 8) })
        addView(Cards.muted(ctx, formatTime(sms.timestamp) + if (sms.processed) " · processed" else " · not processed"))
    }
}

/** Broadcast announcements sent by SMS to every active customer. */
class UpdatesFragment : LiveListFragment() {
    override val hasFab = true
    private var pendingMessage: String? = null

    private val smsPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val message = pendingMessage
        pendingMessage = null
        if (granted && message != null) confirmAndSend(message)
        else if (!granted) Toast.makeText(requireContext(), "SMS permission is needed to send updates", Toast.LENGTH_LONG).show()
    }

    override suspend fun render() {
        val ctx = context ?: return
        val updates = repo.allSms().filter { it.direction == "broadcast" }
        list.removeAllViews()
        list.addView(Cards.section(ctx, "UPDATES (${updates.size})"))
        if (updates.isEmpty()) {
            list.addView(Cards.empty(ctx, "No updates sent yet. Tap + to send an announcement to all active customers."))
            return
        }
        updates.forEach { u ->
            list.addView(Cards.card(ctx) {
                addView(Cards.headerRow(ctx, "Announcement", u.phone, "Successful"))
                addView(Cards.body(ctx, u.body).apply { setPadding(0, 8, 0, 8) })
                addView(Cards.muted(ctx, formatTime(u.timestamp)))
            })
        }
    }

    override fun onFab() {
        val ctx = requireContext()
        val field = TextInputLayout(ctx, null, R.style.HageDialogTextInput).apply {
            hint = "Message to all customers"
            addView(TextInputEditText(context).apply {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                minLines = 3
            })
        }
        val pad = Cards.px(ctx, R.dimen.space_lg)
        MaterialAlertDialogBuilder(ctx)
            .setTitle("New update")
            .setView(LinearLayout(ctx).apply { setPadding(pad, pad / 2, pad, 0); addView(field) })
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Next") { _, _ ->
                val message = field.editText?.text?.toString()?.trim().orEmpty()
                if (message.isBlank()) return@setPositiveButton
                if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED) {
                    confirmAndSend(message)
                } else {
                    pendingMessage = message
                    smsPermission.launch(Manifest.permission.SEND_SMS)
                }
            }
            .show()
    }

    private fun confirmAndSend(message: String) {
        viewLifecycleOwner.lifecycleScope.launch {
            val numbers = repo.activeCustomers().map { it.phone }.filter { it.isNotBlank() }.distinct()
            if (numbers.isEmpty()) {
                Toast.makeText(requireContext(), "No active customers to send to", Toast.LENGTH_SHORT).show()
                return@launch
            }
            MaterialAlertDialogBuilder(requireContext())
                .setTitle("Send to ${numbers.size} customers?")
                .setMessage("This sends a real SMS from this phone to every active customer:\n\n$message")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Send") { _, _ -> send(message, numbers) }
                .show()
        }
    }

    private fun send(message: String, numbers: List<String>) {
        val appContext = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            val sent = withContext(Dispatchers.IO) {
                @Suppress("DEPRECATION")
                val manager = if (android.os.Build.VERSION.SDK_INT >= 31) {
                    appContext.getSystemService(SmsManager::class.java)
                } else {
                    SmsManager.getDefault()
                }
                val parts = manager.divideMessage(message)
                numbers.count { number ->
                    runCatching { manager.sendMultipartTextMessage(number, null, parts, null, null) }
                        .onFailure { Log.w("HageUpdates", "Send to $number failed", it) }
                        .isSuccess
                }
            }
            repo.saveBroadcast(message, sent)
            Toast.makeText(appContext, "Update handed to the SMS app for $sent of ${numbers.size} customers", Toast.LENGTH_LONG).show()
            render()
        }
    }
}

/** Operator notifications worked out from live state: low SIM balance, devices offline, failed or stuck orders. */
class BusinessAlertsFragment : LiveListFragment() {
    private data class Alert(val title: String, val detail: String, val severity: String)

    override suspend fun render() {
        val ctx = context ?: return
        val alerts = mutableListOf<Alert>()

        repo.allSimRoutes().filter { it.enabled && it.balance < it.min_balance }.forEach {
            alerts += Alert(
                "Low SIM balance · ${it.sim_no}",
                "${it.network} float is ${formatMoney(it.balance)} (minimum ${formatMoney(it.min_balance)}). Module B cannot dispatch from this route until it is topped up.",
                "Unsuccessful"
            )
        }
        repo.allDevices().filter { !it.online }.forEach {
            alerts += Alert("Device offline · ${it.name}", "SIM routes on this device are skipped; new orders will stall in Processing.", "Unsuccessful")
        }

        val today = repo.allTransactions().filter { isToday(it.created_at) }
        val failed = today.count { it.status == "Unsuccessful" }
        if (failed > 0) alerts += Alert("$failed failed deliveries today", "Payment received but the bundle was not delivered. Open Transactions → Unsuccessful and reSend.", "Unsuccessful")
        val awaiting = today.count { it.status == "Pending" && it.hold_reason == HOLD_AWAITING_ASSIGNMENT }
        if (awaiting > 0) alerts += Alert("$awaiting new customers awaiting assignment", "Assign a recharge number and bundle so Module B can dispatch.", "Pending")
        val invalid = today.count { it.status == "Invalid" }
        if (invalid > 0) alerts += Alert("$invalid payments match no package", "Pick the service whose price matches the amount paid, or cancel.", "Invalid")
        val stuck = today.count {
            it.status == "Processing" && runCatching { Instant.parse(it.created_at) }.getOrNull()
                ?.isBefore(Instant.now().minusSeconds(15 * 60)) == true
        }
        if (stuck > 0) alerts += Alert("$stuck orders stuck in Processing", "No SIM route has qualified for over 15 minutes — check balances and devices.", "Processing")

        list.removeAllViews()
        list.addView(Cards.section(ctx, "BUSINESS ALERTS (${alerts.size})"))
        if (alerts.isEmpty()) {
            list.addView(Cards.card(ctx) {
                addView(Cards.headerRow(ctx, "All clear", "OK", "Successful"))
                addView(Cards.muted(ctx, "Balances, devices and today's orders need no action."))
            })
            return
        }
        alerts.forEach { a ->
            list.addView(Cards.card(ctx) {
                addView(Cards.headerRow(ctx, a.title, if (a.severity == "Unsuccessful") "Action" else "Review", a.severity))
                addView(Cards.body(ctx, a.detail, 13f, R.color.hage_on_surface_variant).apply { setPadding(0, 8, 0, 0) })
            })
        }
    }

    private fun isToday(iso: String) = runCatching {
        Instant.parse(iso).atZone(ZoneId.systemDefault()).toLocalDate() == LocalDate.now()
    }.getOrDefault(false)
}
