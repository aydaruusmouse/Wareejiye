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
        val name = com.hage.system.ussd.OperatorPrefs(requireContext()).displayName.ifBlank { "Operator" }
        binding.textWelcome.text = "Hello, $name"
        binding.textDate.text = java.time.format.DateTimeFormatter.ofPattern("EEEE, d MMMM").format(java.time.LocalDate.now())

        val main = requireActivity() as MainActivity
        // Every KPI card drills into the matching list.
        // Customers card → the Customers page (bottom tab).
        binding.kpiCustomers.root.setOnClickListener { main.findViewById<com.google.android.material.bottomnavigation.BottomNavigationView>(R.id.bottomNav)?.selectedItemId = R.id.tab_customers }
        binding.kpiSales.root.setOnClickListener { main.openTransactions("Successful") }
        binding.kpiUnsuccessful.root.setOnClickListener { main.openTransactions("Unsuccessful") }
        binding.kpiProcessing.root.setOnClickListener { main.openTransactions("Processing") }
        binding.kpiInvalid.root.setOnClickListener { main.openTransactions("Invalid") }
        binding.kpiPending.root.setOnClickListener { main.openTransactions("Pending") }
        binding.kpiBlocked.root.setOnClickListener { main.openTransactions("Blocked") }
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
        val a = sync.account(ctx) ?: return
        val notice = when {
            !a.allowed -> "⚠ " + sync.blockedReason(ctx)
            a.message.startsWith("Subscription ends") -> "⚠ " + a.message
            else -> null
        }
        if (notice != null) {
            binding.textDate.text = notice
            binding.textDate.setTextColor(ContextCompat.getColor(ctx, R.color.status_failed))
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
        var sales = 0.0
        txs.forEach {
            counts[it.status] = (counts[it.status] ?: 0) + 1
            // Total Sales = amount paid across every transaction today; unpaid pre-orders brought no money in.
            if (it.status != "PreOrder" && it.status != "TimedOut") sales += it.price
        }

        // Total registered customers (same list as the Customers page).
        setKpi(binding.kpiCustomers, repo.allCustomers().size.toString(), "Customers", R.color.kpi_customers)
        setKpi(binding.kpiSales, formatMoney(sales), "Sales", R.color.kpi_sales)
        setKpi(binding.kpiUnsuccessful, (counts["Unsuccessful"] ?: 0).toString(), "Unsuccessful", R.color.kpi_failed)
        setKpi(binding.kpiProcessing, (counts["Processing"] ?: 0).toString(), "Processing", R.color.kpi_processing)
        setKpi(binding.kpiInvalid, (counts["Invalid"] ?: 0).toString(), "Invalid", R.color.kpi_invalid)
        setKpi(binding.kpiPending, (counts["Pending"] ?: 0).toString(), "Pending", R.color.kpi_pending)
        setKpi(binding.kpiBlocked, (counts["Blocked"] ?: 0).toString(), "Blocked", R.color.kpi_blocked)
        setKpi(binding.kpiPreorders, ((counts["Scheduled"] ?: 0) + (counts["PreOrder"] ?: 0)).toString(), "Pre-Orders", R.color.kpi_preorders)

        renderBalance(routes)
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
    }

    private fun renderBalance(routes: List<com.hage.system.data.SimRouteEntity>) {
        binding.textTotalBalance.text = if (routes.isEmpty()) "—" else formatMoney(routes.sumOf { it.balance })
        val row = binding.balanceCard
        row.removeAllViews()
        routes.forEach { route -> row.addView(balanceChip(route.sim_no, formatMoney(route.balance))) }
        if (routes.isEmpty()) row.addView(balanceChip("No SIM yet", "Add one in SIMs"))
    }

    /** Chip on the balance card: SIM number with its balance below. */
    private fun balanceChip(sim: String, amount: String): View {
        val ctx = requireContext()
        val d = resources.displayMetrics.density
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_hero_chip)
            setPadding((18 * d).toInt(), (14 * d).toInt(), (18 * d).toInt(), (14 * d).toInt())
            minimumWidth = (160 * d).toInt()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = (6 * d).toInt() }
            setOnClickListener { (requireActivity() as MainActivity).openDevices(1) }
            addView(TextView(ctx).apply {
                text = sim; textSize = 16f
                setTextColor(ContextCompat.getColor(ctx, R.color.hero_text_muted))
            })
            addView(TextView(ctx).apply {
                text = amount; textSize = 24f
                setPadding(0, (4 * d).toInt(), 0, 0)
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(android.graphics.Color.WHITE)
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

    private fun inPeriod(iso: String): Boolean = try {
        val d = Instant.parse(iso).atZone(ZoneId.systemDefault()).toLocalDate()
        !d.isBefore(periodStart) && !d.isAfter(periodEnd)
    } catch (_: Exception) {
        false
    }

    private fun setPeriod(start: LocalDate, end: LocalDate, label: String) {
        periodStart = start
        periodEnd = end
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
