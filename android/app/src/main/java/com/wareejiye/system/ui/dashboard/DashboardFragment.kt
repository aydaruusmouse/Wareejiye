package com.wareejiye.system.ui.dashboard

import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.wareejiye.system.HageApplication
import com.wareejiye.system.MainActivity
import com.wareejiye.system.R
import com.wareejiye.system.ui.dialogs.DialogForms
import com.wareejiye.system.data.HageRepository
import com.wareejiye.system.databinding.FragmentDashboardBinding
import com.wareejiye.system.databinding.ItemKpiColoredBinding
import com.wareejiye.system.ui.devices.bindDeviceCard
import com.wareejiye.system.ui.formatMoney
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
    private val isHabeeye = com.wareejiye.system.BuildConfig.FLAVOR == "habeeye"

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        _binding = FragmentDashboardBinding.bind(view)
        repo = HageRepository((requireActivity().application as HageApplication).db)
        // Account (business) name from the cloud login, e.g. "Khadar" or "Cantra"; else the operator name.
        val name = com.wareejiye.system.data.BackendSync.account(requireContext())?.businessName?.takeIf { it.isNotBlank() }
            ?: com.wareejiye.system.ussd.OperatorPrefs(requireContext()).displayName.ifBlank { "Operator" }
        binding.textWelcome.text = "Hello, $name"
        binding.textDate.text = java.time.format.DateTimeFormatter.ofPattern("EEEE, d MMMM").format(java.time.LocalDate.now())

        val main = requireActivity() as MainActivity
        // Every KPI card drills into the matching list.
        // Customers = their orders in the selected period; each status tile = Orders filtered to that status, same period.
        binding.kpiCustomers.root.setOnClickListener { openOrders("All") }
        // Sales card → all of today's orders on the Orders page (always the current day, whatever period is selected).
        binding.kpiSales.root.setOnClickListener {
            val today = java.time.LocalDate.now()
            (requireActivity() as MainActivity).openTransactions("All", today, today, "Today")
        }
        binding.kpiUnsuccessful.root.setOnClickListener { openOrders("Unsuccessful") }
        binding.kpiProcessing.root.setOnClickListener { openOrders("Processing") }
        binding.kpiInvalid.root.setOnClickListener { (requireActivity() as MainActivity).openRates() }
        binding.kpiPending.root.setOnClickListener { openOrders("Pending") }
        binding.kpiBlocked.root.setOnClickListener { openOrders("Blocked") }
        binding.kpiPreorders.root.setOnClickListener { openOrders("Transferred") }
        binding.balanceCard.setOnClickListener { main.openDevices(1) }
        binding.textDevicesTitle.setOnClickListener { main.openDevices(0) }
        binding.btnPeriod.setOnClickListener { showPeriodMenu(it) }

        // Habeeye home: drop the "No rate" and "Blocked" status tiles, lay the rest out as a clean 2×2.
        if (isHabeeye) layoutHabeeyeStatusGrid()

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
        val sync = com.wareejiye.system.data.BackendSync
        com.wareejiye.system.data.SendSwitch.offReason(ctx)?.let { r ->
            binding.textDate.text = "⏸ $r"
            binding.textDate.setTextColor(ContextCompat.getColor(ctx, R.color.status_failed))
            // Stopped because of the subscription → same small Renew button.
            val sub = !com.wareejiye.system.data.SendSwitch.subscriptionOk(ctx)
            binding.btnRenewNow.visibility = if (sub) android.view.View.VISIBLE else android.view.View.GONE
            if (sub) binding.btnRenewNow.setOnClickListener { startActivity(android.content.Intent(ctx, com.wareejiye.system.RenewActivity::class.java)) }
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
            binding.btnRenewNow.setOnClickListener { startActivity(android.content.Intent(ctx, com.wareejiye.system.RenewActivity::class.java)) }
        }
    }

    private suspend fun refresh() {
        showAccountNotice()
        val txs = repo.allTransactions().filter { inPeriod(it.created_at) }
        val routes = repo.allSimRoutes()
        val devices = repo.allDevices()

        val counts = mutableMapOf(
            "Pending" to 0, "Processing" to 0, "Successful" to 0, "Transferred" to 0,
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
        // Dollar received (green) and Shilling cash sent (red), same size, evenly spaced.
        val receivedUsd = txs.filter { it.currency != "SLSH" && it.status !in listOf("Cancelled", "Blocked", "Refunded") }.sumOf { it.price }
        val sentSlsh = txs.filter { it.status == "Transferred" && it.payout_currency == "SLSH" }.sumOf { it.payout_amount }
        binding.kpiSales.kpiValue.isSingleLine = false
        // Two lines of content (dollars in / shillings out), but a big shilling amount wraps, so allow a
        // third visual line — otherwise maxLines=2 clips the number and only "↑ SLSH" shows.
        binding.kpiSales.kpiValue.maxLines = 3
        binding.kpiSales.kpiValue.textSize = 16f
        binding.kpiSales.kpiValue.setLineSpacing(6f * resources.displayMetrics.density, 1f)
        val green = ContextCompat.getColor(requireContext(), R.color.status_success)
        val red = ContextCompat.getColor(requireContext(), R.color.status_failed)
        binding.kpiSales.kpiValue.text = android.text.SpannableStringBuilder().apply {
            append("↓ " + formatMoney(receivedUsd))
            setSpan(android.text.style.ForegroundColorSpan(green), 0, length, android.text.Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            append("\n")
            val start = length
            append("↑ SLSH " + "%,.0f".format(sentSlsh))
            setSpan(android.text.style.ForegroundColorSpan(red), start, length, android.text.Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        // Customers card matches the Sales card next to it (same size).
        binding.kpiSales.root.post {
            if (_binding == null) return@post
            binding.kpiCustomers.root.minimumHeight = binding.kpiSales.root.height
            binding.kpiSales.root.minimumHeight = binding.kpiCustomers.root.height
        }
        setKpi(binding.kpiUnsuccessful, (counts["Unsuccessful"] ?: 0).toString(), "Unsuccessful", R.color.kpi_failed)
        setKpi(binding.kpiProcessing, (counts["Processing"] ?: 0).toString(), "Processing", R.color.kpi_processing)
        setKpi(binding.kpiPending, (counts["Pending"] ?: 0).toString(), "Pending", R.color.kpi_pending)
        setKpi(binding.kpiPreorders, (counts["Transferred"] ?: 0).toString(), "Transferred", R.color.kpi_transferred)
        // "No rate" and "Blocked" are hidden on Habeeye home (see layoutHabeeyeStatusGrid).
        if (!isHabeeye) {
            setKpi(binding.kpiInvalid, txs.count { it.status == "Pending" && it.hold_reason == com.wareejiye.system.data.HOLD_NO_RATE }.toString(), "No rate", R.color.kpi_invalid)
            setKpi(binding.kpiBlocked, (counts["Blocked"] ?: 0).toString(), "Blocked", R.color.kpi_blocked)
        }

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
            R.color.kpi_transferred -> R.drawable.ic_save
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
            // Status tile (both brands): icon + label on top, big number below — stacked and centred.
            // Wareejiye shows 6 tiles (3 rows) vs Habeeye's 4 (2 rows), so it uses a more compact size
            // so all six fit the screen without scrolling.
            val compact = !isHabeeye
            val padV = if (compact) 6 else 10
            val iconSz = if (compact) 16 else 20
            val labelSz = if (compact) 11f else 13f
            val numSz = if (compact) 17f else 22f
            val topM = if (compact) 1 else 4
            kpi.root.background = GradientDrawable().apply {
                cornerRadius = 12 * d
                setColor(androidx.core.graphics.ColorUtils.setAlphaComponent(color, 18))
            }
            kpi.root.setPadding((12 * d).toInt(), (padV * d).toInt(), (12 * d).toInt(), (padV * d).toInt())
            (kpi.root as? android.widget.LinearLayout)?.apply { orientation = android.widget.LinearLayout.VERTICAL; gravity = android.view.Gravity.CENTER }
            (kpi.kpiIcon.parent as? android.view.View)?.layoutParams = android.widget.LinearLayout.LayoutParams(android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT)
            (kpi.kpiIcon.parent as? android.widget.LinearLayout)?.gravity = android.view.Gravity.CENTER
            kpi.kpiIcon.layoutParams = kpi.kpiIcon.layoutParams.apply { width = (iconSz * d).toInt(); height = (iconSz * d).toInt() }
            kpi.kpiIcon.setPadding((3 * d).toInt(), (3 * d).toInt(), (3 * d).toInt(), (3 * d).toInt())
            kpi.kpiLabel.layoutParams = android.widget.LinearLayout.LayoutParams(android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = (6 * d).toInt() }
            kpi.kpiLabel.textSize = labelSz
            kpi.kpiValue.gravity = android.view.Gravity.CENTER
            kpi.kpiValue.textSize = numSz
            kpi.kpiValue.setTypeface(null, android.graphics.Typeface.BOLD)
            kpi.kpiValue.setTextColor(color)
            kpi.kpiValue.layoutParams = android.widget.LinearLayout.LayoutParams(android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = (topM * d).toInt(); gravity = android.view.Gravity.CENTER_HORIZONTAL }
        }
    }

    /** Decision panel: how the period compares with the previous one, and what needs action now. */
    private suspend fun renderInsights(txs: List<com.wareejiye.system.data.TransactionEntity>, routes: List<com.wareejiye.system.data.SimRouteEntity>) {
        val ctx = requireContext()
        val box = binding.insightsBox
        box.removeAllViews()
        val P = com.wareejiye.system.data.Profit
        val rate = P.slshPerUsd(ctx)
        fun usd(t: com.wareejiye.system.data.TransactionEntity) = if (t.currency == "SLSH") t.price / rate else t.price
        fun money(v: Double) = "$" + "%,.2f".format(v)

        // Previous period of the same length, for comparison.
        val all = repo.allTransactions()
        val (from, to) = periodBounds()
        val len = java.time.Duration.between(from, to)
        val prev = all.filter { t -> runCatching { java.time.Instant.parse(t.created_at) }.getOrNull()?.let { it >= from.minus(len) && it < from } == true }
        fun sales(l: List<com.wareejiye.system.data.TransactionEntity>) = l.filter { it.status == "Successful" || it.status == "Transferred" }.sumOf { usd(it) }
        fun profit(l: List<com.wareejiye.system.data.TransactionEntity>) = l.filter { it.status == "Successful" || it.status == "Transferred" }.sumOf { usd(it) - it.data }
        fun change(now: Double, before: Double): Pair<String, Int> = when {
            before <= 0 && now <= 0 -> "—" to R.color.hage_muted
            before <= 0 -> "new" to R.color.status_success
            else -> {
                val pct = (now - before) * 100 / before
                (if (pct >= 0) "▲ " else "▼ ") + "%.0f%%".format(kotlin.math.abs(pct)) to (if (pct >= 0) R.color.status_success else R.color.status_failed)
            }
        }
        val ok = txs.count { it.status == "Successful" || it.status == "Transferred" }
        val failed = txs.count { it.status == "Unsuccessful" }
        val successRate = if (ok + failed == 0) "—" else "${ok * 100 / (ok + failed)}%"

        // What needs action now (not limited to the period).
        val main = requireActivity() as MainActivity
        val actions = mutableListOf<Triple<String, String, () -> Unit>>()
        val noRate = all.count { it.status == "Pending" && it.hold_reason == com.wareejiye.system.data.HOLD_NO_RATE }
        if (noRate > 0) actions += Triple("Payments with no rate — add one", "$noRate order(s)") { main.openRates() }
        val failedAll = all.count { it.status == "Unsuccessful" }
        if (failedAll > 0) actions += Triple("Not transferred — check and resend", "$failedAll order(s)") { main.openTransactions("Unsuccessful") }

        box.addView(com.wareejiye.system.ui.common.Cards.section(ctx, "NEEDS YOUR ACTION"))
        box.addView(com.wareejiye.system.ui.common.Cards.card(ctx) {
            if (actions.isEmpty()) addView(com.wareejiye.system.ui.common.Cards.muted(ctx, "✓ Nothing waiting — everything is up to date."))
            actions.forEach { (label, value, go) ->
                addView(insightRow(ctx, label, value, "›", R.color.hage_primary).apply {
                    isClickable = true
                    setBackgroundResource(android.R.drawable.list_selector_background)
                    setOnClickListener { go() }
                })
            }
        })
    }

    private fun com.wareejiye.system.data.TransactionEntity.needsAssignmentCompat() =
        status == "Invalid" || (status == "Pending" && hold_reason == com.wareejiye.system.data.HOLD_AWAITING_ASSIGNMENT)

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

    /** Places the four Habeeye status tiles in a clean 2×2 grid and drops "No rate" / "Blocked". */
    private fun layoutHabeeyeStatusGrid() {
        val grid = binding.statusGrid
        val d = resources.displayMetrics.density
        // Physically remove the two tiles Habeeye doesn't show, so the remaining four auto-flow into a clean
        // 2×2 (columnCount=2) with no manual row/column specs to fight.
        listOf(binding.kpiInvalid.root, binding.kpiBlocked.root).forEach { if (it.parent === grid) grid.removeView(it) }
        listOf(binding.kpiPending.root, binding.kpiProcessing.root, binding.kpiUnsuccessful.root, binding.kpiPreorders.root).forEach { v ->
            val lp = android.widget.GridLayout.LayoutParams()
            lp.width = 0
            lp.height = android.view.ViewGroup.LayoutParams.WRAP_CONTENT
            lp.columnSpec = android.widget.GridLayout.spec(android.widget.GridLayout.UNDEFINED, 1f)
            val m = (3 * d).toInt(); lp.setMargins(m, m, m, m)
            v.layoutParams = lp
            v.minimumHeight = (92 * d).toInt()
            (v as? android.widget.LinearLayout)?.minimumHeight = (92 * d).toInt()
        }
    }

    /** Size the status tiles so the grid occupies exactly the space left below the cards — the page fits
     *  the screen with no scrolling and no gap, whatever else is above it. */
    private fun fitStatusPanel() {
        val grid = binding.statusGrid
        grid.post {
            if (_binding == null) return@post
            val scroll = binding.root as? android.view.ViewGroup ?: return@post
            val content = scroll.getChildAt(0) ?: return@post
            if (scroll.height == 0 || grid.height == 0) return@post
            val tiles = (0 until grid.childCount).map { grid.getChildAt(it) }.filter { it.visibility != View.GONE }
            if (tiles.isEmpty()) return@post
            val rows = if (isHabeeye) 2 else 3
            val d = resources.displayMetrics.density
            if (isHabeeye) {
                // Habeeye: the 4 tiles auto-flow into a 2×2. Size each to exactly the space left below the cards
                // (minus a little slack so the greeting above is never pushed into a scroll). Applied as
                // minimumHeight with height WRAP_CONTENT, so the number is never clipped.
                val others = content.height - grid.height
                val availForGrid = scroll.height - others
                if (availForGrid <= 0) return@post
                val lp0 = tiles.first().layoutParams as? android.view.ViewGroup.MarginLayoutParams
                val vMargin = (lp0?.topMargin ?: 0) + (lp0?.bottomMargin ?: 0)
                val target = (availForGrid / rows - vMargin - (8 * d).toInt()).coerceAtLeast((84 * d).toInt())
                val cur = tiles.first().height
                if (kotlin.math.abs(target - cur) < 2) return@post   // already right — stop
                tiles.forEach { v ->
                    v.minimumHeight = target
                    (v as? android.widget.LinearLayout)?.minimumHeight = target
                    v.layoutParams = v.layoutParams.apply { height = android.view.ViewGroup.LayoutParams.WRAP_CONTENT }
                }
                grid.requestLayout()
                return@post
            }
            // Wareejiye: 6 tiles (3 rows) are tight, so size them to exactly the space left below the cards
            // (shrink or grow) — the page fits with no scrolling and no gap.
            val others = content.height - grid.height
            val availForGrid = scroll.height - others
            if (availForGrid <= 0) return@post
            val lp0 = tiles.first().layoutParams as? android.view.ViewGroup.MarginLayoutParams
            val vMargin = (lp0?.topMargin ?: 0) + (lp0?.bottomMargin ?: 0)
            val target = (availForGrid / rows - vMargin).coerceAtLeast((44 * d).toInt())
            val cur = tiles.first().height
            if (kotlin.math.abs(target - cur) < 2) return@post   // already the right size — stop (no oscillation)
            tiles.forEach { v ->
                v.minimumHeight = target
                (v as? android.widget.LinearLayout)?.minimumHeight = target
                v.layoutParams = v.layoutParams.apply { height = target }
            }
            grid.requestLayout()
        }
    }

    /** Top card: Dollar and Shilling wallet balances (from 222/898 SMS, the ZAAD reply after a transfer, or SIMs → refresh). */
    private fun renderBalance(@Suppress("UNUSED_PARAMETER") allRoutes: List<com.wareejiye.system.data.SimRouteEntity>) {
        val ctx = requireContext()
        val wb = com.wareejiye.system.data.WalletBalance
        val usd = wb.usd(ctx); val slsh = wb.slsh(ctx)
        val latest = listOfNotNull(usd, slsh).maxByOrNull { it.at }
        binding.textTotalBalance.text = latest?.let { "Updated " + com.wareejiye.system.ui.formatTime(java.time.Instant.ofEpochMilli(it.at).toString()) } ?: "Not read yet"
                val row = binding.balanceCard
        row.removeAllViews()
        row.addView(balanceChip("Dollar", usd?.let { "$" + "%,.2f".format(it.amount) } ?: "—"))
        row.addView(balanceChip("Shilling", slsh?.let { "%,.0f".format(it.amount) } ?: "—"))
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
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                .apply { marginEnd = (6 * d).toInt() }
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

    private fun renderDevices(devices: List<com.wareejiye.system.data.DeviceEntity>) {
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
        (requireActivity() as com.wareejiye.system.MainActivity).openTransactions(status, periodStart, periodEnd, periodLabel)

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
        com.wareejiye.system.ui.SomaliText.translateMenu(popup.menu, requireContext())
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
