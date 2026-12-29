package com.wareejiye.system.ui.messaging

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
import com.wareejiye.system.HageApplication
import com.wareejiye.system.R
import com.wareejiye.system.data.HOLD_AWAITING_ASSIGNMENT
import com.wareejiye.system.data.HageRepository
import com.wareejiye.system.data.SmsMessageEntity
import com.wareejiye.system.databinding.FragmentHubBinding
import com.wareejiye.system.ui.HubPagerAdapter
import com.wareejiye.system.ui.common.Cards
import com.wareejiye.system.ui.formatMoney
import com.wareejiye.system.ui.formatTime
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
        val tabs = listOf("Inbox", "Sent", "Groups")
        binding.viewPager.adapter = HubPagerAdapter(this, listOf(SmsFragment(), SentSmsFragment(), UpdatesFragment()))
        TabLayoutMediator(binding.tabLayout, binding.viewPager) { tab, pos -> tab.text = tabs[pos] }.attach()
    }
}

/** Base for the code-built list screens: a scrolling column refreshed every few seconds. */
abstract class LiveListFragment : Fragment() {
    protected lateinit var repo: HageRepository
    protected lateinit var list: LinearLayout

    open val hasFab = false
    /** Search box + date chips above the list (SMS tabs). */
    open val hasFilterBar = false
    protected var qNumber = ""
    protected var qText = ""
    private var from: java.time.LocalDate? = null   // null = all dates
    private var to: java.time.LocalDate? = null
    private var periodLabel = "All dates"
    private var dateBtn: android.widget.TextView? = null
    private var filterBtn: android.widget.ImageButton? = null

    /** True when the SMS matches the filter (number / message) and is inside the chosen dates. */
    protected fun passes(number: String, body: String, iso: String): Boolean {
        if (qNumber.isNotBlank() && !number.contains(qNumber)) return false
        if (qText.isNotBlank() && !body.contains(qText, ignoreCase = true)) return false
        val f = from ?: return true
        val d = runCatching { java.time.Instant.parse(iso).atZone(java.time.ZoneId.systemDefault()).toLocalDate() }.getOrNull() ?: return false
        return !d.isBefore(f) && !d.isAfter(to ?: f)
    }

    private fun setPeriod(f: java.time.LocalDate?, t: java.time.LocalDate?, label: String) {
        from = f; to = t; periodLabel = label
        dateBtn?.text = "$label ▾"
        reload()
    }

    /** Same choices as the Dashboard date button. */
    private fun showPeriodMenu(anchor: View) {
        val today = java.time.LocalDate.now()
        val popup = android.widget.PopupMenu(requireContext(), anchor)
        listOf("All dates", "Today", "Yesterday", "Last 7 days", "This month", "Last month", "Pick a day or range…")
            .forEachIndexed { i, o -> popup.menu.add(0, i, i, o) }
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                0 -> setPeriod(null, null, "All dates")
                1 -> setPeriod(today, today, "Today")
                2 -> today.minusDays(1).let { setPeriod(it, it, "Yesterday") }
                3 -> setPeriod(today.minusDays(6), today, "Last 7 days")
                4 -> setPeriod(today.withDayOfMonth(1), today, "This month")
                5 -> today.minusMonths(1).let { m -> setPeriod(m.withDayOfMonth(1), m.withDayOfMonth(m.lengthOfMonth()),
                    java.time.format.DateTimeFormatter.ofPattern("MMMM").format(m)) }
                6 -> {
                    val picker = com.google.android.material.datepicker.MaterialDatePicker.Builder.dateRangePicker().setTitleText("Select day or range").build()
                    picker.addOnPositiveButtonClickListener { sel ->
                        val st = java.time.Instant.ofEpochMilli(sel.first).atZone(java.time.ZoneOffset.UTC).toLocalDate()
                        val en = java.time.Instant.ofEpochMilli(sel.second ?: sel.first).atZone(java.time.ZoneOffset.UTC).toLocalDate()
                        val fmt = java.time.format.DateTimeFormatter.ofPattern("d MMM")
                        setPeriod(st, en, if (st == en) fmt.format(st) else "${fmt.format(st)} – ${fmt.format(en)}")
                    }
                    picker.show(parentFragmentManager, "sms_period")
                }
            }
            true
        }
        popup.show()
    }

    /** Same style as the Orders filter: a form with Number and Message. */
    private fun showFilter() {
        com.wareejiye.system.ui.dialogs.FormDialogFragment.newInstance("Filter SMS", listOf("Number", "Message"), listOf(qNumber, qText)).apply {
            onSave = { v ->
                val host = this@LiveListFragment
                host.qNumber = v[0].trim(); host.qText = v[1].trim()
                host.filterBtn?.setColorFilter(ContextCompat.getColor(host.requireContext(),
                    if (host.qNumber.isNotBlank() || host.qText.isNotBlank()) R.color.hage_primary else R.color.hage_on_surface_variant))
                host.reload()
            }
        }.show(parentFragmentManager, "sms_filter")
    }

    private fun filterBar(ctx: android.content.Context): View {
        val pad = Cards.px(ctx, R.dimen.space_lg)
        val dp = ctx.resources.displayMetrics.density
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(pad, pad / 2, pad, pad / 4)
            setBackgroundColor(ContextCompat.getColor(ctx, R.color.hage_bg))
            dateBtn = android.widget.TextView(ctx).apply {
                text = "$periodLabel ▾"
                textSize = 13f; setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(ContextCompat.getColor(ctx, R.color.hage_primary))
                setBackgroundResource(R.drawable.bg_tile)
                setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_calendar, 0, 0, 0)
                compoundDrawablePadding = (6 * dp).toInt()
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding((12 * dp).toInt(), 0, (12 * dp).toInt(), 0)
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, (34 * dp).toInt())
                setOnClickListener { showPeriodMenu(it) }
            }
            addView(dateBtn)
            addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
            filterBtn = android.widget.ImageButton(ctx).apply {
                setImageResource(R.drawable.ic_filter)
                setColorFilter(ContextCompat.getColor(ctx, R.color.hage_on_surface_variant))
                setBackgroundResource(R.drawable.bg_tile)
                contentDescription = "Filter SMS"
                layoutParams = LinearLayout.LayoutParams((40 * dp).toInt(), (40 * dp).toInt())
                setOnClickListener { showFilter() }
            }
            addView(filterBtn)
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val ctx = requireContext()
        val pad = Cards.px(ctx, R.dimen.space_lg)
        list = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, pad * 5)
        }
        val scrollView = NestedScrollView(ctx).apply {
            setBackgroundColor(ContextCompat.getColor(ctx, R.color.hage_bg))
            clipToPadding = false
            addView(list)
        }
        // Optional fixed filter bar above the scrolling list.
        val scroll: View = if (!hasFilterBar) scrollView else LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(filterBar(ctx))
            addView(scrollView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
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
    override val hasFilterBar = true
    override suspend fun render() {
        val ctx = context ?: return
        val messages = repo.allSms().filter { it.direction == "inbound" && passes(it.phone, it.body, it.timestamp) }.take(300)
        list.removeAllViews()
        list.addView(statStrip(ctx, listOf(
            Triple("Received", messages.size.toString(), "Processing"),
            Triple("Today", messages.count { isToday(it.timestamp) }.toString(), "Successful"),
            Triple("Payments", messages.count { it.phone == "222" || it.phone == "898" }.toString(), "Scheduled")
        )))
        if (messages.isEmpty()) { list.addView(Cards.empty(ctx, "No SMS received yet.")); return }
        messages.forEach { m ->
            val payment = m.phone == "222" || m.phone == "898"
            list.addView(messageCard(ctx, m.phone, if (payment) (if (m.phone == "222") "ZAAD payment" else "EVC payment") else "Message",
                if (payment) "Successful" else "Blocked", m.body, formatTime(m.timestamp), if (payment) "$" else "✉"))
        }
    }
}

/** Every SMS the app sent: automatic messages (top-up / extra / refund) and group messages, with their status. */
class SentSmsFragment : LiveListFragment() {
    override val hasFilterBar = true
    private var filter = "All"

    override suspend fun render() {
        val ctx = context ?: return
        val sent = repo.allSms().filter { it.direction.startsWith("outbound") && passes(it.phone, it.body, it.timestamp) }
        val shown = sent.filter { m ->
            when (filter) {
                "Automatic" -> m.sim_type.startsWith("auto_")
                "Group" -> m.sim_type.startsWith("group")
                "Failed" -> m.direction == "outbound-failed"
                else -> true
            }
        }.take(300)
        list.removeAllViews()
        list.addView(statStrip(ctx, listOf(
            Triple("Today", sent.count { isToday(it.timestamp) }.toString(), "Processing"),
            Triple("Automatic", sent.count { it.sim_type.startsWith("auto_") }.toString(), "Successful"),
            Triple("Delivered", sent.count { it.direction == "outbound-delivered" }.toString(), "Scheduled"),
            Triple("Failed", sent.count { it.direction == "outbound-failed" }.toString(), "Unsuccessful")
        )))
        // Filter chips
        list.addView(android.widget.HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            addView(LinearLayout(ctx).apply {
                listOf("All", "Automatic", "Group", "Failed").forEach { f ->
                    addView(Cards.chip(ctx, f + " " + when (f) {
                        "Automatic" -> sent.count { it.sim_type.startsWith("auto_") }
                        "Group" -> sent.count { it.sim_type.startsWith("group") }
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
            val (label, status) = com.wareejiye.system.data.SmsOut.kindLabel(m.sim_type)
            val failed = m.direction == "outbound-failed"
            val icon = when { m.sim_type == "auto_topup" -> "↑"; m.sim_type == "auto_extra" -> "+"; m.sim_type == "auto_refund" -> "↩"
                m.sim_type.startsWith("group") -> "👥"; else -> "✉" }
            val (st, stColor) = com.wareejiye.system.data.SmsOut.statusLabel(m.direction)
            list.addView(messageCard(ctx, m.phone, "$label · $st", if (failed) "Unsuccessful" else stColor,
                m.body, formatTime(m.timestamp), icon))
        }
    }
}

/** Shared message card: header (who · chip), body, time. */
/** Message row like a chat list: coloured type icon · number + time · type label · 3-line preview (tap to expand). */
internal fun messageCard(ctx: android.content.Context, who: String, chipText: String, chipStatus: String, body: String, time: String,
                         icon: String = "✉") = LinearLayout(ctx).apply {
    val d = ctx.resources.displayMetrics.density
    fun dp(v: Int) = (v * d).toInt()
    val color = androidx.core.content.ContextCompat.getColor(ctx, com.wareejiye.system.ui.StatusColors.textRes(chipStatus))
    orientation = LinearLayout.HORIZONTAL
    setPadding(dp(14), dp(12), dp(14), dp(12))
    background = android.graphics.drawable.GradientDrawable().apply {
        cornerRadius = 14 * d; setColor(android.graphics.Color.WHITE)
        setStroke(dp(1), androidx.core.content.ContextCompat.getColor(ctx, R.color.hage_card_stroke))
    }
    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) }
    // Type icon
    addView(android.widget.TextView(ctx).apply {
        text = icon; textSize = 16f; gravity = android.view.Gravity.CENTER
        setTextColor(color)
        background = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.OVAL
            setColor(androidx.core.graphics.ColorUtils.setAlphaComponent(color, 30))
        }
        layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(12) }
    })
    addView(LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        // Number ........ time
        addView(LinearLayout(ctx).apply {
            gravity = android.view.Gravity.CENTER_VERTICAL
            addView(android.widget.TextView(ctx).apply {
                text = who; textSize = 15f; setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(androidx.core.content.ContextCompat.getColor(ctx, R.color.hage_on_surface))
                maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(android.widget.TextView(ctx).apply {
                text = time; textSize = 11f
                setTextColor(androidx.core.content.ContextCompat.getColor(ctx, R.color.hage_muted))
            })
        })
        // Type label
        addView(Cards.chip(ctx, chipText, chipStatus).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) }
        })
        // Preview, tap to expand
        val bodyView = android.widget.TextView(ctx).apply {
            text = body.trim(); textSize = 13f; maxLines = 3; ellipsize = android.text.TextUtils.TruncateAt.END
            setLineSpacing(3f, 1f)
            setTextColor(androidx.core.content.ContextCompat.getColor(ctx, R.color.hage_on_surface_variant))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) }
        }
        addView(bodyView)
        this@apply.setOnClickListener { bodyView.maxLines = if (bodyView.maxLines == 3) Int.MAX_VALUE else 3 }
    })
}

/** Row of small stat tiles at the top of a tab. */
internal fun statStrip(ctx: android.content.Context, items: List<Triple<String, String, String>>) = LinearLayout(ctx).apply {
    val d = ctx.resources.displayMetrics.density
    orientation = LinearLayout.HORIZONTAL
    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = (12 * d).toInt() }
    items.forEachIndexed { i, (label, value, status) ->
        val color = androidx.core.content.ContextCompat.getColor(ctx, com.wareejiye.system.ui.StatusColors.textRes(status))
        addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = android.view.Gravity.CENTER
            setPadding(0, (10 * d).toInt(), 0, (10 * d).toInt())
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 12 * d; setColor(androidx.core.graphics.ColorUtils.setAlphaComponent(color, 22))
            }
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (i > 0) marginStart = (6 * d).toInt()
            }
            addView(android.widget.TextView(ctx).apply {
                text = value; textSize = 18f; setTypeface(typeface, android.graphics.Typeface.BOLD); setTextColor(color)
                gravity = android.view.Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            })
            addView(android.widget.TextView(ctx).apply {
                text = label; textSize = 11f
                gravity = android.view.Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                setTextColor(androidx.core.content.ContextCompat.getColor(ctx, R.color.hage_muted))
            })
        })
    }
}

/** Broadcast announcements sent by SMS to every active customer. */
class UpdatesFragment : LiveListFragment() {
    override val hasFab = true
    override val hasFilterBar = true
    private var pendingMessage: String? = null

    private val smsPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val message = pendingMessage
        pendingMessage = null
        if (granted && message != null) openBroadcastForm()
        else if (!granted) Toast.makeText(requireContext(), "SMS permission is needed to send updates", Toast.LENGTH_LONG).show()
    }

    override suspend fun render() {
        val ctx = context ?: return
        val updates = repo.allSms().filter { it.direction == "broadcast" && passes(it.phone, it.body, it.timestamp) }
        val all = repo.allSms()
        list.removeAllViews()
        val groupMsgs = all.filter { it.sim_type.startsWith("group") }
        list.addView(statStrip(ctx, listOf(
            Triple("Campaigns", updates.size.toString(), "Scheduled"),
            Triple("Delivered", groupMsgs.count { it.direction == "outbound-delivered" }.toString(), "Successful"),
            Triple("Failed", groupMsgs.count { it.direction == "outbound-failed" }.toString(), "Unsuccessful")
        )))
        // Saved recipient lists: tap to see the numbers or delete.
        val lists = savedLists()
        if (lists.isNotEmpty()) {
            list.addView(Cards.section(ctx, "SAVED LISTS · ${lists.size}"))
            list.addView(Cards.card(ctx) {
                lists.forEach { (name, nums) ->
                    addView(Cards.statRow(ctx, name, "${nums.size} numbers  ›").apply {
                        isClickable = true
                        setOnClickListener {
                            com.wareejiye.system.ui.SoDialog(ctx).setTitle(name)
                                .setMessage(nums.joinToString(separator = "\n"))
                                .setNegativeButton("Delete list") { _, _ -> deleteList(name); reload() }
                                .setPositiveButton("Close", null).show()
                        }
                    })
                }
            })
            list.addView(Cards.section(ctx, "CAMPAIGNS"))
        }
        if (updates.isEmpty()) {
            list.addView(Cards.empty(ctx, "No campaigns yet. Tap + to send an SMS to a group of customers."))
            return
        }
        updates.forEach { u -> list.addView(campaignCard(ctx, u, all.filter { it.sim_type == u.sim_type && it.direction != "broadcast" })) }
    }

    /** Campaign: name, message, delivery report (delivered / sent / failed / sending) and success rate. Tap for the list. */
    private fun campaignCard(ctx: android.content.Context, c: SmsMessageEntity, msgs: List<SmsMessageEntity>) = Cards.card(ctx) {
        val total = msgs.size
        val delivered = msgs.count { it.direction == "outbound-delivered" }
        val sentOnly = msgs.count { it.direction == "outbound" }
        val failed = msgs.count { it.direction == "outbound-failed" }
        val sending = total - delivered - sentOnly - failed
        val rate = if (total == 0) 0 else delivered * 100 / total
        addView(Cards.headerRow(ctx, c.phone.ifBlank { "Campaign" }, "$rate% delivered", if (rate >= 80) "Successful" else if (rate >= 40) "Pending" else "Unsuccessful"))
        addView(Cards.muted(ctx, formatTime(c.timestamp) + " · $total recipients"))
        addView(Cards.body(ctx, c.body).apply { setPadding(0, 10, 0, 10); maxLines = 3; ellipsize = android.text.TextUtils.TruncateAt.END })
        // Progress bar: delivered (green) / sent (blue) / failed (red)
        val d = ctx.resources.displayMetrics.density
        addView(LinearLayout(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (8 * d).toInt()).apply { bottomMargin = (8 * d).toInt() }
            background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = 4 * d; setColor(0xFFEDEDF2.toInt()) }
            clipToOutline = true
            listOf(delivered to "Successful", sentOnly to "Processing", failed to "Unsuccessful").forEach { (n, st) ->
                if (n > 0) addView(View(ctx).apply {
                    setBackgroundColor(ContextCompat.getColor(ctx, com.wareejiye.system.ui.StatusColors.textRes(st)))
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, n.toFloat())
                })
            }
            if (sending > 0 || total == 0) addView(View(ctx).apply { layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, maxOf(sending, 1).toFloat()) })
        })
        addView(Cards.statRow(ctx, "Delivered", delivered.toString(), R.color.status_success))
        addView(Cards.statRow(ctx, "Sent (no delivery report yet)", sentOnly.toString()))
        addView(Cards.statRow(ctx, "Failed / not delivered", failed.toString(), if (failed > 0) R.color.status_failed else R.color.hage_on_surface))
        if (sending > 0) addView(Cards.statRow(ctx, "Still sending", sending.toString(), R.color.status_pending))
        isClickable = true
        setOnClickListener { showRecipients(ctx, c.phone, msgs) }
    }

    private fun showRecipients(ctx: android.content.Context, name: String, msgs: List<SmsMessageEntity>) {
        val lines = msgs.sortedBy { it.direction }.joinToString("\n") { m -> m.phone + "  —  " + com.wareejiye.system.data.SmsOut.statusLabel(m.direction).first }
        com.wareejiye.system.ui.SoDialog(ctx).setTitle(name).setMessage(lines.ifBlank { "No recipients" }).setPositiveButton("Close", null).show()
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
    // ---- Saved recipient lists (name -> numbers), kept on the phone.
    private fun listsPrefs() = requireContext().getSharedPreferences("hage_sms_lists", android.content.Context.MODE_PRIVATE)
    private fun savedLists(): Map<String, List<String>> = runCatching {
        val o = org.json.JSONObject(listsPrefs().getString("lists", "{}") ?: "{}")
        o.keys().asSequence().associateWith { k -> o.getJSONArray(k).let { a -> (0 until a.length()).map { a.getString(it) } } }
    }.getOrDefault(emptyMap())
    private fun saveList(name: String, numbers: List<String>) {
        val o = runCatching { org.json.JSONObject(listsPrefs().getString("lists", "{}") ?: "{}") }.getOrDefault(org.json.JSONObject())
        o.put(name, org.json.JSONArray(numbers))
        listsPrefs().edit().putString("lists", o.toString()).apply()
    }
    private fun deleteList(name: String) {
        val o = runCatching { org.json.JSONObject(listsPrefs().getString("lists", "{}") ?: "{}") }.getOrDefault(org.json.JSONObject())
        o.remove(name); listsPrefs().edit().putString("lists", o.toString()).apply()
    }

    private val BY_FILTER = "By filter (package / customers / wallet)"
    private val PICK = "Pick numbers from the list"
    private fun listLabel(name: String, n: Int) = "List: $name ($n)"

    private fun openBroadcastForm() {
        val ctx = requireContext()
        val app = requireActivity().application as com.wareejiye.system.HageApplication
        viewLifecycleOwner.lifecycleScope.launch {
            val customers = app.db.customerDao().getAll()
            val pkgs = app.db.customerPackageDao().getAll().associateBy { it.sender }
            val sims = app.db.simRouteDao().getAll().filter { it.enabled }
            val pkgLabels = listOf("All packages") + pkgs.values.map { it.service + " · " + "%,.0f".format(it.price) }.distinct().sorted()
            val simLabels = sims.map { it.sim_no + " · " + (if (it.network.equals("Telesom", true)) "Telesom" else "Somtel") }
            val lists = savedLists()
            val recipientOptions = listOf(BY_FILTER, PICK) + lists.map { (n, nums) -> listLabel(n, nums.size) }

            val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; val p = Cards.px(ctx, R.dimen.space_lg); setPadding(p, p / 2, p, 0) }
            val inflater = LayoutInflater.from(ctx)
            val fName = com.wareejiye.system.ui.dialogs.FormDialogUi.addField(box, inflater, "Campaign name (e.g. December offer)")
            val fWho = com.wareejiye.system.ui.dialogs.FormDialogUi.addDropdown(box, "Recipients", recipientOptions, BY_FILTER)
            val fPkg = com.wareejiye.system.ui.dialogs.FormDialogUi.addDropdown(box, "Package", pkgLabels, pkgLabels.first())
            fPkg.visibility = View.GONE   // no packages in the exchange app: always "All packages"
            val fStatus = com.wareejiye.system.ui.dialogs.FormDialogUi.addDropdown(box, "Customers", listOf("Active", "Active + Blocked", "Blocked"), "Active")
            val fWallet = com.wareejiye.system.ui.dialogs.FormDialogUi.addDropdown(box, "Wallet", listOf("Any", "Has balance"), "Any")
            val fTo = com.wareejiye.system.ui.dialogs.FormDialogUi.addDropdown(box, "Send to", listOf("Sender numbers", "Receive numbers"), "Sender numbers")
            val fSim = com.wareejiye.system.ui.dialogs.FormDialogUi.addDropdown(box, "Send from SIM", simLabels.ifEmpty { listOf("Default SIM") }, simLabels.getOrElse(0) { "Default SIM" })
            val fMsg = com.wareejiye.system.ui.dialogs.FormDialogUi.addField(box, inflater, "Message — use {name} {wallet} {phone} {recharge} {package}",
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
            // Filter fields only matter for "By filter".
            fun filterVisible(on: Boolean) = listOf(fPkg, fStatus, fWallet).forEach { (it.parent as? View)?.visibility = if (on) View.VISIBLE else View.GONE }
            (fWho.editText as? android.widget.AutoCompleteTextView)?.setOnItemClickListener { _, _, pos, _ -> filterVisible(pos == 0) }
            // Smaller text in this form (labels and inputs).
            fun shrink(v: View) {
                if (v is android.widget.EditText) v.textSize = 13f
                else if (v is android.widget.TextView) v.textSize = 11f
                if (v is android.view.ViewGroup) for (i in 0 until v.childCount) shrink(v.getChildAt(i))
            }
            shrink(box)
            fun TextInputLayout.v() = editText?.text?.toString()?.trim().orEmpty()

            com.wareejiye.system.ui.SoDialog(ctx)
                .setTitle("New group SMS")
                .setView(android.widget.ScrollView(ctx).apply { addView(box) })
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Next") { _, _ ->
                    val text = fMsg.v()
                    if (text.isBlank()) { Toast.makeText(ctx, "Write a message", Toast.LENGTH_SHORT).show(); return@setPositiveButton }
                    val campaign = fName.v().ifBlank { "Campaign " + java.time.LocalDate.now() }
                    val simId = sims.getOrNull(simLabels.indexOf(fSim.v()))?.id
                    val recharge = fTo.v() == "Receive numbers"
                    val byPhone = customers.associateBy { it.phone }
                    val byRecharge = customers.associateBy { it.recharge_number }
                    // Personalise one message per number.
                    fun personal(num: String): Pair<String, String> {
                        val c = byPhone[num] ?: byRecharge[num]
                        return num to com.wareejiye.system.data.SmsOut.fill(text, c)
                    }
                    fun numberOf(c: com.wareejiye.system.data.CustomerEntity) = if (recharge) c.recharge_number else c.phone
                    val go: (List<String>) -> Unit = { nums ->
                        val targets = nums.filter { it.isNotBlank() }.distinct().map { personal(it) }
                        if (targets.isEmpty()) Toast.makeText(ctx, "No numbers selected", Toast.LENGTH_SHORT).show()
                        else confirmGroup(ctx, campaign, fSim.v(), simId, text, targets)
                    }
                    when (val who = fWho.v()) {
                        PICK -> pickNumbers(ctx, customers, pkgs, recharge, ::numberOf, go)
                        BY_FILTER -> go(customers.filter { c ->
                            val pk = pkgs[c.phone]
                            (fPkg.v() == "All packages" || (pk != null && pk.service + " · " + "%,.0f".format(pk.price) == fPkg.v())) &&
                                when (fStatus.v()) { "Blocked" -> c.status != "Active"; "Active + Blocked" -> true; else -> c.status == "Active" } &&
                                (fWallet.v() != "Has balance" || c.balance > 0)
                        }.map(::numberOf))
                        else -> go(lists.entries.firstOrNull { (n, nums) -> listLabel(n, nums.size) == who }?.value.orEmpty())
                    }
                }
                .show()
        }
    }

    /** Checklist of customers (name · number · package) to choose recipients one by one. */
    private fun pickNumbers(
        ctx: android.content.Context, customers: List<com.wareejiye.system.data.CustomerEntity>,
        pkgs: Map<String, com.wareejiye.system.data.CustomerPackageEntity>, recharge: Boolean,
        numberOf: (com.wareejiye.system.data.CustomerEntity) -> String, onDone: (List<String>) -> Unit
    ) {
        val rows = customers.filter { numberOf(it).isNotBlank() }.sortedBy { (it.name ?: "~") + it.phone }
        val labels = rows.map { c ->
            listOfNotNull(c.name?.takeIf { it.isNotBlank() }, numberOf(c), pkgs[c.phone]?.service).joinToString("  ·  ")
        }.toTypedArray()
        val checked = BooleanArray(rows.size)
        com.wareejiye.system.ui.SoDialog(ctx)
            .setTitle("Pick ${if (recharge) "recharge" else "sender"} numbers")
            .setMultiChoiceItems(labels, checked) { _, i, on -> checked[i] = on }
            .setNeutralButton("Select all", null)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Next") { _, _ -> onDone(rows.filterIndexed { i, _ -> checked[i] }.map(numberOf)) }
            .create().apply {
                setOnShowListener {
                    getButton(android.content.DialogInterface.BUTTON_NEUTRAL).setOnClickListener {
                        val all = !checked.all { it }
                        for (i in checked.indices) { checked[i] = all; listView.setItemChecked(i, all) }
                    }
                }
            }.show()
    }

    /** Confirm, with "Save as list" so these recipients can be reused. */
    private fun confirmGroup(ctx: android.content.Context, campaign: String, simLabel: String, simId: String?, text: String,
                             targets: List<Pair<String, String>>) {
        com.wareejiye.system.ui.SoDialog(ctx)
            .setTitle("“$campaign” — send to ${targets.size} numbers?")
            .setMessage("From $simLabel. SMS are sent one by one in the background.\n\nExample:\n${targets.first().second}")
            .setNeutralButton("Save as list") { _, _ ->
                val input = android.widget.EditText(ctx).apply { hint = "List name (e.g. VIP customers)"; setText(campaign) }
                com.wareejiye.system.ui.SoDialog(ctx).setTitle("Save ${targets.size} numbers as a list")
                    .setView(LinearLayout(ctx).apply { val p = Cards.px(ctx, R.dimen.space_lg); setPadding(p, p / 2, p, 0); addView(input) })
                    .setNegativeButton("Cancel") { _, _ -> confirmGroup(ctx, campaign, simLabel, simId, text, targets) }
                    .setPositiveButton("Save") { _, _ ->
                        val name = input.text.toString().trim().ifBlank { campaign }
                        saveList(name, targets.map { it.first })
                        Toast.makeText(ctx, "List “$name” saved — choose it under Recipients next time", Toast.LENGTH_LONG).show()
                        confirmGroup(ctx, campaign, simLabel, simId, text, targets)
                    }.show()
            }
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Send") { _, _ -> sendGroup(targets, simId, text, campaign) }
            .show()
    }

    private fun sendGroup(targets: List<Pair<String, String>>, simId: String?, template: String, campaign: String) {
        val app = requireActivity().application as com.wareejiye.system.HageApplication
        Toast.makeText(app, "Sending ${targets.size} SMS in the background…", Toast.LENGTH_LONG).show()
        app.appScope.launch {
            val kind = com.wareejiye.system.data.SmsOut.groupKind(java.util.UUID.randomUUID().toString())
            com.wareejiye.system.data.HageRepository(app.db).saveBroadcast(template, campaign, kind)
            var ok = 0
            targets.forEach { (num, body) ->
                if (com.wareejiye.system.data.SmsOut.send(app, app.db, num, body, simId, kind = kind)) ok++
                kotlinx.coroutines.delay(3000)   // slow, steady sending (Android limits bulk SMS)
            }
            withContext(Dispatchers.Main) { Toast.makeText(app, "“$campaign”: $ok of ${targets.size} sent — see the delivery report in Groups", Toast.LENGTH_LONG).show() }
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


/** True when an ISO timestamp (stored in UTC) falls on today's local date. */
internal fun isToday(iso: String): Boolean = runCatching {
    java.time.Instant.parse(iso).atZone(java.time.ZoneId.systemDefault()).toLocalDate() == java.time.LocalDate.now()
}.getOrDefault(false)
