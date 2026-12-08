package com.hage.system.ui.dashboard

import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.hage.system.HageApplication
import com.hage.system.MainActivity
import com.hage.system.R
import com.hage.system.ui.dialogs.DialogForms
import com.hage.system.data.HageRepository
import com.hage.system.databinding.FragmentDashboardBinding
import com.hage.system.databinding.ItemKpiColoredBinding
import com.hage.system.ui.devices.bindDeviceCard
import com.hage.system.ui.formatMoney
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

class DashboardFragment : Fragment(R.layout.fragment_dashboard) {
    private var _binding: FragmentDashboardBinding? = null
    private val binding get() = _binding!!
    private lateinit var repo: HageRepository

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        _binding = FragmentDashboardBinding.bind(view)
        repo = HageRepository((requireActivity().application as HageApplication).db)
        // Account (business) name from the cloud login, e.g. "Khadar" or "Cantra"; else the operator name.
        val name = com.hage.system.data.BackendSync.account(requireContext())?.businessName?.takeIf { it.isNotBlank() }
            ?: com.hage.system.ussd.OperatorPrefs(requireContext()).displayName.ifBlank { "Operator" }
        binding.textWelcome.text = "Hello, $name"
        binding.textDate.text = java.time.format.DateTimeFormatter.ofPattern("EEEE, d MMMM").format(java.time.LocalDate.now())

        val main = requireActivity() as MainActivity
        // Every KPI card drills into the matching list.
        // Customers = their orders in the selected period; each status tile = Orders filtered to that status, same period.
        binding.kpiCustomers.root.setOnClickListener { openOrders("All") }
        binding.kpiSales.root.setOnClickListener { openOrders("Successful") }
        binding.kpiUnsuccessful.root.setOnClickListener { openOrders("Unsuccessful") }
        binding.kpiProcessing.root.setOnClickListener { openOrders("Processing") }
        binding.kpiInvalid.root.setOnClickListener { openOrders("Invalid") }
        binding.kpiPending.root.setOnClickListener { openOrders("Pending") }
        binding.kpiBlocked.root.setOnClickListener { openOrders("Blocked") }
        binding.kpiPreorders.root.setOnClickListener { main.openPreOrders() }
        binding.balanceCard.setOnClickListener { main.openDevices(1) }
        binding.textDevicesTitle.setOnClickListener { main.openDevices(0) }
        binding.btnPeriod.setOnClickListener { showPeriodMenu(it) }

        viewLifecycleOwner.lifecycleScope.launch {
            while (isActive) {
                refresh()
                delay(3000)
            }
        }
    }

    /** Subscription notice under the greeting when sending is paused or the plan ends soon. */
    private fun showAccountNotice() {
        val ctx = requireContext()
        val sync = com.hage.system.data.BackendSync
        com.hage.system.data.SendSwitch.offReason(ctx)?.let { r ->
            binding.textDate.text = "⏸ $r"
            binding.textDate.setTextColor(ContextCompat.getColor(ctx, R.color.status_failed))
            // Stopped because of the subscription → same small Renew button.
            val sub = !com.hage.system.data.SendSwitch.subscriptionOk(ctx)
            binding.btnRenewNow.visibility = if (sub) android.view.View.VISIBLE else android.view.View.GONE
            if (sub) binding.btnRenewNow.setOnClickListener { startActivity(android.content.Intent(ctx, com.hage.system.RenewActivity::class.java)) }
            return
        }
        val a = sync.account(ctx) ?: return
        val notice = when {
            a.status == "pending" -> null
            !a.allowed -> "⚠ Sending stopped — subscription expired"
            a.inGrace -> "⚠ Expired — sending stops in ${a.graceDays + a.daysLeft} day(s)"
            a.daysLeft < a.remindDays -> "⚠ Subscription ends in ${a.daysLeft} day(s)"
            else -> null
        }
        binding.btnRenewNow.visibility = if (notice != null) android.view.View.VISIBLE else android.view.View.GONE
        if (notice != null) {
            binding.textDate.text = notice
            binding.textDate.setTextColor(ContextCompat.getColor(ctx, R.color.status_failed))
            binding.btnRenewNow.setOnClickListener { startActivity(android.content.Intent(ctx, com.hage.system.RenewActivity::class.java)) }
        }
    }

    private suspend fun refresh() {
        showAccountNotice()
        val txs = repo.allTransactions().filter { inPeriod(it.created_at) }
        val routes = repo.allSimRoutes()
        val devices = repo.allDevices()

        val counts = mutableMapOf(
            "Pending" to 0, "Processing" to 0, "Successful" to 0,
            "Unsuccessful" to 0, "Invalid" to 0, "Blocked" to 0, "Scheduled" to 0, "PreOrder" to 0
        )
        var salesUsd = 0.0
        var salesSlsh = 0.0
        txs.forEach {
            counts[it.status] = (counts[it.status] ?: 0) + 1
            // Total Sales = amount paid across every transaction today; unpaid pre-orders brought no money in.
            if (it.status != "PreOrder" && it.status != "TimedOut" && it.status != "Cancelled") {
                if (it.currency == "SLSH") salesSlsh += it.price else salesUsd += it.price
            }
        }

        // Customers = unique senders who placed orders in the selected period (cancelled and unpaid pre-orders excluded).
        val norm = { p: String -> p.filter { it.isDigit() }.trimStart('0').takeLast(9) }
        val periodCustomers = txs.filter { it.status != "Cancelled" && it.status != "PreOrder" }
            .map { norm(it.sender) }.filter { it.isNotEmpty() }.toSet().size
        setKpi(binding.kpiCustomers, periodCustomers.toString(), "Customers", R.color.kpi_customers)
        setKpi(binding.kpiSales, formatMoney(salesUsd), "Sales", R.color.kpi_sales)
        // Second line: shilling sales, smaller, under the dollar total.
        binding.kpiSales.kpiValue.isSingleLine = false
        binding.kpiSales.kpiValue.maxLines = 2
        // SLSH on top (large), dollars underneath (smaller).
        binding.kpiSales.kpiValue.text = android.text.SpannableStringBuilder("SLSH " + "%,.0f".format(salesSlsh)).apply {
            append("\n")
            val start = length
            append(formatMoney(salesUsd))
            setSpan(android.text.style.RelativeSizeSpan(0.62f), start, length, android.text.Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        // Customers card matches the Sales card next to it (same size).
        binding.kpiSales.root.post {
            if (_binding == null) return@post
            binding.kpiCustomers.root.minimumHeight = binding.kpiSales.root.height
            binding.kpiSales.root.minimumHeight = binding.kpiCustomers.root.height
        }
        setKpi(binding.kpiUnsuccessful, (counts["Unsuccessful"] ?: 0).toString(), "Unsuccessful", R.color.kpi_failed)
        setKpi(binding.kpiProcessing, (counts["Processing"] ?: 0).toString(), "Processing", R.color.kpi_processing)
        setKpi(binding.kpiInvalid, (counts["Invalid"] ?: 0).toString(), "Invalid", R.color.kpi_invalid)
        setKpi(binding.kpiPending, (counts["Pending"] ?: 0).toString(), "Pending", R.color.kpi_pending)
        setKpi(binding.kpiBlocked, (counts["Blocked"] ?: 0).toString(), "Blocked", R.color.kpi_blocked)
        setKpi(binding.kpiPreorders, ((counts["Scheduled"] ?: 0) + (counts["PreOrder"] ?: 0)).toString(), "Pre-Orders", R.color.kpi_preorders)

        renderBalance(routes)
        fitStatusPanel()
        binding.insightsBox.visibility = View.GONE   // Home shows only the balance card and status cards.
        // Devices are managed under Devices & SIMs — not shown on Home.
        binding.textDevicesTitle.visibility = View.GONE
        binding.devicesList.visibility = View.GONE
    }

    /** White tile; the status colour shows only on the small icon chip. */
    private fun setKpi(kpi: ItemKpiColoredBinding, value: String, label: String, fg: Int) {
        val ctx = requireContext()
        val icon = when (fg) {
            R.color.kpi_customers -> R.drawable.ic_nav_customers
            R.color.kpi_sales -> R.drawable.ic_nav_transactions
            R.color.kpi_failed -> R.drawable.ic_close
            R.color.kpi_processing -> R.drawable.ic_refresh
            R.color.kpi_invalid -> R.drawable.ic_info
            R.color.kpi_pending -> R.drawable.ic_form_invoice
            R.color.kpi_blocked -> R.drawable.ic_form_block
            else -> R.drawable.ic_form_order
        }
        val color = ContextCompat.getColor(ctx, fg)
        kpi.kpiIcon.setImageResource(icon)
        kpi.kpiIcon.setColorFilter(color)
        kpi.kpiIcon.background = GradientDrawable().apply {
            cornerRadius = 9f * resources.displayMetrics.density
            setColor(androidx.core.graphics.ColorUtils.setAlphaComponent(color, 28))
        }
        kpi.root.isClickable = true
        kpi.kpiValue.text = value
        kpi.kpiLabel.text = label
        val d = resources.displayMetrics.density
        if (fg == R.color.kpi_sales || fg == R.color.kpi_customers) {
            // Headline card: coloured top accent, large number.
            kpi.root.background = android.graphics.drawable.LayerDrawable(arrayOf(
                ContextCompat.getDrawable(ctx, R.drawable.bg_tile)!!,
                GradientDrawable().apply { setColor(color); cornerRadii = floatArrayOf(14 * d, 14 * d, 14 * d, 14 * d, 0f, 0f, 0f, 0f) }
            )).apply { setLayerHeight(1, (4 * d).toInt()); setLayerGravity(1, android.view.Gravity.TOP) }
            kpi.kpiValue.textSize = 22f
            if (fg == R.color.kpi_customers) {
                // Customers: label and number centred, like the status tiles.
                (kpi.kpiIcon.parent as? android.widget.LinearLayout)?.gravity = android.view.Gravity.CENTER
                kpi.kpiLabel.layoutParams = android.widget.LinearLayout.LayoutParams(android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = (8 * d).toInt() }
                (kpi.kpiValue.layoutParams as android.widget.LinearLayout.LayoutParams).gravity = android.view.Gravity.CENTER_HORIZONTAL
                kpi.kpiValue.textSize = 28f
                (kpi.root as? android.widget.LinearLayout)?.gravity = android.view.Gravity.CENTER_VERTICAL
            }
        } else {
            // Compact status tile: centred, number in the status colour, small label.
            kpi.root.background = GradientDrawable().apply {
                cornerRadius = 12 * d
                setColor(androidx.core.graphics.ColorUtils.setAlphaComponent(color, 18))
            }
            // Two per row, one line: [icon] label ……… number (tall enough to fill the page).
            kpi.root.setPadding((12 * d).toInt(), (14 * d).toInt(), (14 * d).toInt(), (14 * d).toInt())
            (kpi.root as? android.widget.LinearLayout)?.apply { orientation = android.widget.LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL }
            (kpi.kpiIcon.parent as? android.view.View)?.layoutParams = android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            (kpi.kpiIcon.parent as? android.widget.LinearLayout)?.gravity = android.view.Gravity.CENTER_VERTICAL
            kpi.kpiIcon.layoutParams = kpi.kpiIcon.layoutParams.apply { width = (18 * d).toInt(); height = (18 * d).toInt() }
            kpi.kpiIcon.setPadding((3 * d).toInt(), (3 * d).toInt(), (3 * d).toInt(), (3 * d).toInt())
            kpi.kpiLabel.layoutParams = android.widget.LinearLayout.LayoutParams(android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = (4 * d).toInt() }
            kpi.kpiLabel.textSize = 13f
            kpi.kpiValue.textSize = 24f
            kpi.kpiValue.setTextColor(color)
            kpi.kpiValue.layoutParams = android.widget.LinearLayout.LayoutParams(android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { gravity = android.view.Gravity.CENTER_VERTICAL }
        }
    }

    /** Decision panel: how the period compares with the previous one, and what needs action now. */
    private suspend fun renderInsights(txs: List<com.hage.system.data.TransactionEntity>, routes: List<com.hage.system.data.SimRouteEntity>) {
        val ctx = requireContext()
        val box = binding.insightsBox
        box.removeAllViews()
        val P = com.hage.system.data.Profit
        val rate = P.slshPerUsd(ctx)
        fun usd(t: com.hage.system.data.TransactionEntity) = if (t.currency == "SLSH") t.price / rate else t.price
        fun money(v: Double) = "$" + "%,.2f".format(v)

        // Previous period of the same length, for comparison.
        val all = repo.allTransactions()
        val (from, to) = periodBounds()
        val len = java.time.Duration.between(from, to)
        val prev = all.filter { t -> runCatching { java.time.Instant.parse(t.created_at) }.getOrNull()?.let { it >= from.minus(len) && it < from } == true }
        fun sales(l: List<com.hage.system.data.TransactionEntity>) = l.filter { it.status == "Successful" }.sumOf { usd(it) }
        fun profit(l: List<com.hage.system.data.TransactionEntity>) = l.filter { it.status == "Successful" }.sumOf { usd(it) - it.data }
        fun change(now: Double, before: Double): Pair<String, Int> = when {
            before <= 0 && now <= 0 -> "—" to R.color.hage_muted
            before <= 0 -> "new" to R.color.status_success
            else -> {
                val pct = (now - before) * 100 / before
                (if (pct >= 0) "▲ " else "▼ ") + "%.0f%%".format(kotlin.math.abs(pct)) to (if (pct >= 0) R.color.status_success else R.color.status_failed)
            }
        }
        val ok = txs.count { it.status == "Successful" }
        val failed = txs.count { it.status == "Unsuccessful" }
        val successRate = if (ok + failed == 0) "—" else "${ok * 100 / (ok + failed)}%"

        // What needs action now (not limited to the period).
        val main = requireActivity() as MainActivity
        val actions = mutableListOf<Triple<String, String, () -> Unit>>()
        val toAssign = all.count { it.needsAssignmentCompat() }
        if (toAssign > 0) actions += Triple("Assign recharge / package", "$toAssign order(s)") { main.openTransactions("Pending") }
        val topUp = all.filter { it.status == "Pending" && it.hold_reason == com.hage.system.data.HOLD_TOPUP }
        if (topUp.isNotEmpty()) actions += Triple("Waiting for customer top-up", "${topUp.size} order(s)") { main.openTransactions("Pending") }
        val manual = all.count { it.status == "Pending" && (it.hold_reason == com.hage.system.data.HOLD_AUTO_SEND_OFF || it.hold_reason == com.hage.system.data.HOLD_KEPT_BALANCE) }
        if (manual > 0) actions += Triple("Send manually", "$manual order(s)") { main.openTransactions("Pending") }
        val failedAll = all.count { it.status == "Unsuccessful" }
        if (failedAll > 0) actions += Triple("Failed — resend or refund", "$failedAll order(s)") { main.openTransactions("Unsuccessful") }
        val owed = repo.allCustomers().filter { it.balance > 0 }
        if (owed.isNotEmpty()) actions += Triple("Customer balances to refund/use", "${owed.size} · " + "%,.0f".format(owed.sumOf { it.balance })) {
            main.findViewById<com.google.android.material.bottomnavigation.BottomNavigationView>(R.id.bottomNav)?.selectedItemId = R.id.tab_customers
        }

        box.addView(com.hage.system.ui.common.Cards.section(ctx, "NEEDS YOUR ACTION"))
        box.addView(com.hage.system.ui.common.Cards.card(ctx) {
            if (actions.isEmpty()) addView(com.hage.system.ui.common.Cards.muted(ctx, "✓ Nothing waiting — everything is up to date."))
            actions.forEach { (label, value, go) ->
                addView(insightRow(ctx, label, value, "›", R.color.hage_primary).apply {
                    isClickable = true
                    setBackgroundResource(android.R.drawable.list_selector_background)
                    setOnClickListener { go() }
                })
            }
        })
    }

    private fun com.hage.system.data.TransactionEntity.needsAssignmentCompat() =
        status == "Invalid" || (status == "Pending" && hold_reason == com.hage.system.data.HOLD_AWAITING_ASSIGNMENT)

    /** Row: label · value · small coloured note on the right. */
    private fun insightRow(ctx: android.content.Context, label: String, value: String, note: String, noteColor: Int): View {
        val d = resources.displayMetrics.density
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(0, (10 * d).toInt(), 0, (10 * d).toInt())
            addView(TextView(ctx).apply {
                text = label; textSize = 14f
                setTextColor(ContextCompat.getColor(ctx, R.color.hage_on_surface_variant))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(TextView(ctx).apply {
                text = value; textSize = 15f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(ContextCompat.getColor(ctx, R.color.hage_on_surface))
            })
            addView(TextView(ctx).apply {
                text = note; textSize = 12f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(ContextCompat.getColor(ctx, noteColor))
                setPadding((10 * d).toInt(), 0, 0, 0)
                minWidth = (56 * d).toInt()
                gravity = android.view.Gravity.END
            })
        }
    }

    /** Stretch the status tiles so the panel ends right above the bottom menu (no scrolling, no gap). */
    private fun fitStatusPanel() {
        val grid = binding.statusGrid
        grid.post {
            if (_binding == null) return@post
            val scroll = binding.root as? android.view.ViewGroup ?: return@post
            val content = scroll.getChildAt(0) ?: return@post
            val free = scroll.height - content.height
            if (free == 0) return@post
            val rows = 3
            val tiles = (0 until grid.childCount).map { grid.getChildAt(it) }
            val cur = tiles.firstOrNull()?.height ?: return@post
            val target = (cur + free / rows).coerceAtLeast((48 * resources.displayMetrics.density).toInt())
            if (kotlin.math.abs(target - cur) < 2) return@post
            tiles.forEach { it.minimumHeight = target; (it as? android.widget.LinearLayout)?.minimumHeight = target }
            tiles.forEach { v -> v.layoutParams = v.layoutParams.apply { height = target } }
            grid.requestLayout()
        }
    }

    private fun renderBalance(allRoutes: List<com.hage.system.data.SimRouteEntity>) {
        // Reseller balance = Somtel SIMs only; the Telesom (ZAAD money) SIM is not shown here.
        val routes = allRoutes.filter { !it.network.equals("Telesom", true) }
        binding.textTotalBalance.text = if (routes.isEmpty()) "—" else formatMoney(routes.sumOf { it.balance })
        val row = binding.balanceCard
        row.removeAllViews()
        routes.forEach { route -> row.addView(balanceChip(route.sim_no, formatMoney(route.balance), route.enabled && route.balance < LOW_BALANCE_USD)) }
        if (routes.isEmpty()) row.addView(balanceChip("No SIM yet", "Add one in SIMs"))
    }

    /** Chip on the balance card: SIM number with its balance below. */
    private fun balanceChip(sim: String, amount: String, low: Boolean = false): View {
        val ctx = requireContext()
        val d = resources.displayMetrics.density
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_hero_chip)
            // Fits its content: as wide as the SIM number / balance, no fixed minimum.
            setPadding((14 * d).toInt(), (8 * d).toInt(), (14 * d).toInt(), (8 * d).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = (6 * d).toInt() }
            setOnClickListener { (requireActivity() as MainActivity).openDevices(1) }
            addView(TextView(ctx).apply {
                text = sim; textSize = 16f
                setTextColor(ContextCompat.getColor(ctx, R.color.hero_text_muted))
            })
            addView(TextView(ctx).apply {
                text = amount; textSize = 22f
                setPadding(0, (2 * d).toInt(), 0, 0)
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(android.graphics.Color.WHITE)
            })
            // Low reseller balance warning, right on the top card.
            if (low) addView(TextView(ctx).apply {
                text = "⚠ Low balance — top up"; textSize = 12f
                setPadding(0, (4 * d).toInt(), 0, 0)
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(android.graphics.Color.parseColor("#FFC107"))
            })
        }
    }

    private fun renderDevices(devices: List<com.hage.system.data.DeviceEntity>) {
        val list = binding.devicesList
        list.removeAllViews()
        if (devices.isEmpty()) {
            list.addView(TextView(requireContext()).apply {
                text = "No devices connected"
                setTextColor(ContextCompat.getColor(context, R.color.hage_muted))
            })
            return
        }
        val inflater = LayoutInflater.from(requireContext())
        devices.forEach { device ->
            val row = inflater.inflate(R.layout.item_manage_device, list, false)
            bindDeviceCard(row, device)
            row.findViewById<View>(R.id.btnDeleteDevice).visibility = View.GONE
            row.setOnClickListener {
                DialogForms.editDevice(requireContext(), repo, device) {
                    viewLifecycleOwner.lifecycleScope.launch { refresh() }
                }.show(parentFragmentManager, "edit_device")
            }
            list.addView(row)
        }
    }

    /** Selected period for the stat cards (inclusive dates). */
    private var periodStart: LocalDate = LocalDate.now()
    private var periodEnd: LocalDate = LocalDate.now()
    private var periodLabel = "Today"

    /** Opens Orders with this status and the same date range as Home. */
    private fun openOrders(status: String) =
        (requireActivity() as com.hage.system.MainActivity).openTransactions(status, periodStart, periodEnd, periodLabel)

    /** Start (inclusive) and end (exclusive) of the selected period. */
    private fun periodBounds(): Pair<Instant, Instant> =
        periodStart.atStartOfDay(ZoneId.systemDefault()).toInstant() to periodEnd.plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant()

    /** Warn on Home when the reseller balance drops below this (USD). */
    private val LOW_BALANCE_USD = 1.0

    private fun inPeriod(iso: String): Boolean = try {
        val d = Instant.parse(iso).atZone(ZoneId.systemDefault()).toLocalDate()
        !d.isBefore(periodStart) && !d.isAfter(periodEnd)
    } catch (_: Exception) {
        false
    }

    private fun setPeriod(start: LocalDate, end: LocalDate, label: String) {
        periodStart = start
        periodEnd = end
        periodLabel = label
        binding.textPeriodTitle.text = label
        binding.btnPeriod.text = "$label ▾"
        viewLifecycleOwner.lifecycleScope.launch { refresh() }
    }

    private fun showPeriodMenu(anchor: View) {
        val today = LocalDate.now()
        val popup = android.widget.PopupMenu(requireContext(), anchor)
        val options = listOf("Today", "Yesterday", "Last 7 days", "This month", "Last month", "Pick a day or range…")
        options.forEachIndexed { i, o -> popup.menu.add(0, i, i, o) }
        com.hage.system.ui.SomaliText.translateMenu(popup.menu, requireContext())
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                0 -> setPeriod(today, today, "Today")
                1 -> today.minusDays(1).let { setPeriod(it, it, "Yesterday") }
                2 -> setPeriod(today.minusDays(6), today, "Last 7 days")
                3 -> setPeriod(today.withDayOfMonth(1), today, "This month")
                4 -> today.minusMonths(1).let { m -> setPeriod(m.withDayOfMonth(1), m.withDayOfMonth(m.lengthOfMonth()), DateTimeFormatter.ofPattern("MMMM").format(m)) }
                5 -> showRangePicker()
            }
            true
        }
        popup.show()
    }

    /** Calendar: tap one day, or a start and end day. */
    private fun showRangePicker() {
        val picker = com.google.android.material.datepicker.MaterialDatePicker.Builder.dateRangePicker()
            .setTitleText("Select day or range")
            .build()
        picker.addOnPositiveButtonClickListener { sel ->
            val zone = java.time.ZoneOffset.UTC
            val start = Instant.ofEpochMilli(sel.first).atZone(zone).toLocalDate()
            val end = Instant.ofEpochMilli(sel.second ?: sel.first).atZone(zone).toLocalDate()
            val fmt = DateTimeFormatter.ofPattern("d MMM")
            setPeriod(start, end, if (start == end) fmt.format(start) else "${fmt.format(start)} – ${fmt.format(end)}")
        }
        picker.show(parentFragmentManager, "period")
    }

    private fun isToday(iso: String): Boolean = try {
        Instant.parse(iso).atZone(ZoneId.systemDefault()).toLocalDate() == LocalDate.now()
    } catch (_: Exception) {
        true
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }
}
