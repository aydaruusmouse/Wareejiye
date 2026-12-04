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
        // Inbox = received · Sent = automatic + single messages · Group SMS = broadcasts · Alerts = business alerts.
        val tabs = listOf("Inbox", "Sent", "Group SMS", "Alerts")
        binding.viewPager.adapter = HubPagerAdapter(this, listOf(SmsFragment(), SentSmsFragment(), UpdatesFragment(), BusinessAlertsFragment()))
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
        val messages = repo.allSms().filter { it.direction == "inbound" }.take(200)
        list.removeAllViews()
        list.addView(Cards.section(ctx, "INBOX · ${messages.size}"))
        if (messages.isEmpty()) { list.addView(Cards.empty(ctx, "No SMS received yet.")); return }
        messages.forEach { m -> list.addView(messageCard(ctx, "From ${m.phone}", if (m.processed) "Read" else "New",
            if (m.processed) "Blocked" else "Pending", m.body, formatTime(m.timestamp))) }
    }
}

/** Every SMS the app sent: automatic messages (top-up / extra / refund) and group messages, with their status. */
class SentSmsFragment : LiveListFragment() {
    private var filter = "All"

    override suspend fun render() {
        val ctx = context ?: return
        val sent = repo.allSms().filter { it.direction.startsWith("outbound") }
        val shown = sent.filter { m ->
            when (filter) {
                "Automatic" -> m.sim_type.startsWith("auto_")
                "Group" -> m.sim_type == "group"
                "Failed" -> m.direction == "outbound-failed"
                else -> true
            }
        }.take(300)
        list.removeAllViews()
        list.addView(Cards.section(ctx, "SENT · ${sent.size}"))
        // Filter chips
        list.addView(android.widget.HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            addView(LinearLayout(ctx).apply {
                listOf("All", "Automatic", "Group", "Failed").forEach { f ->
                    addView(Cards.chip(ctx, f + " " + when (f) {
                        "Automatic" -> sent.count { it.sim_type.startsWith("auto_") }
                        "Group" -> sent.count { it.sim_type == "group" }
                        "Failed" -> sent.count { it.direction == "outbound-failed" }
                        else -> sent.size
                    }, if (f == filter) "Successful" else "Blocked").apply {
                        setPadding(28, 14, 28, 14)
                        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = 16; bottomMargin = 16 }
                        setOnClickListener { filter = f; viewLifecycleOwner.lifecycleScope.launch { render() } }
                    })
                }
            })
        })
        if (shown.isEmpty()) {
            list.addView(Cards.empty(ctx, "Nothing sent yet. Automatic messages are switched on in Settings → Customer SMS."))
            return
        }
        shown.forEach { m ->
            val (label, status) = com.hage.system.data.SmsOut.kindLabel(m.sim_type)
            val failed = m.direction == "outbound-failed"
            list.addView(messageCard(ctx, "To ${m.phone}", if (failed) "Failed" else label, if (failed) "Unsuccessful" else status,
                m.body, formatTime(m.timestamp)))
        }
    }
}

/** Shared message card: header (who · chip), body, time. */
internal fun messageCard(ctx: android.content.Context, who: String, chipText: String, chipStatus: String, body: String, time: String) =
    Cards.card(ctx) {
        addView(Cards.headerRow(ctx, who, chipText, chipStatus))
        addView(Cards.body(ctx, body).apply { setPadding(0, 10, 0, 10); setLineSpacing(4f, 1f) })
        addView(Cards.muted(ctx, time))
    }

/** Broadcast announcements sent by SMS to every active customer. */
class UpdatesFragment : LiveListFragment() {
    override val hasFab = true
    private var pendingMessage: String? = null

    private val smsPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val message = pendingMessage
        pendingMessage = null
        if (granted && message != null) openBroadcastForm()
        else if (!granted) Toast.makeText(requireContext(), "SMS permission is needed to send updates", Toast.LENGTH_LONG).show()
    }

    override suspend fun render() {
        val ctx = context ?: return
        val updates = repo.allSms().filter { it.direction == "broadcast" }
        list.removeAllViews()
        list.addView(Cards.section(ctx, "GROUP SMS · ${updates.size}"))
        if (updates.isEmpty()) {
            list.addView(Cards.empty(ctx, "No group SMS yet. Tap + to send a message to a group of customers."))
            return
        }
        updates.forEach { u -> list.addView(messageCard(ctx, "Group message", u.phone, "Scheduled", u.body, formatTime(u.timestamp))) }
    }

    override fun onFab() {
        if (ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
            pendingMessage = ""
            smsPermission.launch(Manifest.permission.SEND_SMS)
            return
        }
        openBroadcastForm()
    }

    /** Group SMS: filter customers (package, status, wallet), choose sender/recharge numbers and the SIM. */
    private fun openBroadcastForm() {
        val ctx = requireContext()
        val app = requireActivity().application as com.hage.system.HageApplication
        viewLifecycleOwner.lifecycleScope.launch {
            val customers = app.db.customerDao().getAll()
            val pkgs = app.db.customerPackageDao().getAll().associateBy { it.sender }
            val sims = app.db.simRouteDao().getAll().filter { it.enabled }
            val pkgLabels = listOf("All packages") + pkgs.values.map { it.service + " · " + "%,.0f".format(it.price) }.distinct().sorted()
            val simLabels = sims.map { it.sim_no + " · " + (if (it.network.equals("Telesom", true)) "Telesom" else "Somtel") }

            val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; val p = Cards.px(ctx, R.dimen.space_lg); setPadding(p, p / 2, p, 0) }
            val inflater = LayoutInflater.from(ctx)
            val fPkg = com.hage.system.ui.dialogs.FormDialogUi.addDropdown(box, "Package", pkgLabels, pkgLabels.first())
            val fStatus = com.hage.system.ui.dialogs.FormDialogUi.addDropdown(box, "Customers", listOf("Active", "Active + Blocked", "Blocked"), "Active")
            val fWallet = com.hage.system.ui.dialogs.FormDialogUi.addDropdown(box, "Wallet", listOf("Any", "Has balance"), "Any")
            val fTo = com.hage.system.ui.dialogs.FormDialogUi.addDropdown(box, "Send to", listOf("Sender numbers", "Recharge numbers"), "Sender numbers")
            val fSim = com.hage.system.ui.dialogs.FormDialogUi.addDropdown(box, "Send from SIM", simLabels.ifEmpty { listOf("Default SIM") }, simLabels.getOrElse(0) { "Default SIM" })
            val fMsg = com.hage.system.ui.dialogs.FormDialogUi.addField(box, inflater, "Message ({name}, {wallet} allowed)",
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
            fun TextInputLayout.v() = editText?.text?.toString()?.trim().orEmpty()

            MaterialAlertDialogBuilder(ctx)
                .setTitle("New group SMS")
                .setView(android.widget.ScrollView(ctx).apply { addView(box) })
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Next") { _, _ ->
                    val text = fMsg.v()
                    if (text.isBlank()) { Toast.makeText(ctx, "Write a message", Toast.LENGTH_SHORT).show(); return@setPositiveButton }
                    val chosen = customers.filter { c ->
                        val pk = pkgs[c.phone]
                        (fPkg.v() == "All packages" || (pk != null && pk.service + " · " + "%,.0f".format(pk.price) == fPkg.v())) &&
                            when (fStatus.v()) { "Blocked" -> c.status != "Active"; "Active + Blocked" -> true; else -> c.status == "Active" } &&
                            (fWallet.v() != "Has balance" || c.balance > 0)
                    }
                    // One SMS per number (sender and/or recharge), personalised.
                    val targets = chosen.flatMap { c ->
                        val nums = if (fTo.v() == "Recharge numbers") listOf(c.recharge_number) else listOf(c.phone)
                        nums.filter { it.isNotBlank() }.map { it to text.replace("{name}", c.name ?: "").replace("{wallet}", "SLSH " + "%,.0f".format(c.balance)) }
                    }.distinctBy { it.first }
                    if (targets.isEmpty()) { Toast.makeText(ctx, "No customers match", Toast.LENGTH_SHORT).show(); return@setPositiveButton }
                    val simId = sims.getOrNull(simLabels.indexOf(fSim.v()))?.id
                    MaterialAlertDialogBuilder(ctx)
                        .setTitle("Send to ${targets.size} numbers?")
                        .setMessage("From ${fSim.v()}. SMS are sent one by one in the background.\n\nExample:\n${targets.first().second}")
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Send") { _, _ -> sendGroup(targets, simId, text) }
                        .show()
                }
                .show()
        }
    }

    private fun sendGroup(targets: List<Pair<String, String>>, simId: String?, template: String) {
        val app = requireActivity().application as com.hage.system.HageApplication
        Toast.makeText(app, "Sending ${targets.size} SMS in the background…", Toast.LENGTH_LONG).show()
        app.appScope.launch {
            var ok = 0
            targets.forEach { (num, body) ->
                if (com.hage.system.data.SmsOut.send(app, app.db, num, body, simId, kind = "group")) ok++
                kotlinx.coroutines.delay(3000)   // slow, steady sending (Android limits bulk SMS)
            }
            com.hage.system.data.HageRepository(app.db).saveBroadcast(template, ok, targets.size)
            withContext(Dispatchers.Main) { Toast.makeText(app, "Group SMS: $ok of ${targets.size} sent", Toast.LENGTH_LONG).show() }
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
