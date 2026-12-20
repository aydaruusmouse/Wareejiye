package com.wareejiye.system.ui.transactions

import android.os.Bundle
import android.view.View
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.wareejiye.system.HageApplication
import com.wareejiye.system.R
import com.wareejiye.system.data.HageRepository
import com.wareejiye.system.data.TransactionFilter
import com.wareejiye.system.databinding.FragmentTransactionsBinding
import com.wareejiye.system.ui.dialogs.DialogForms
import com.wareejiye.system.ussd.OperatorPrefs
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class TransactionsFragment : Fragment(R.layout.fragment_transactions) {
    private var _binding: FragmentTransactionsBinding? = null
    private val binding get() = _binding!!
    private lateinit var repo: HageRepository
    private lateinit var adapter: TransactionAdapter
    private var filter = TransactionFilter()

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        _binding = FragmentTransactionsBinding.bind(view)
        repo = HageRepository((requireActivity().application as HageApplication).db)
        val initialStatus = arguments?.getString(ARG_STATUS) ?: "All"
        filter = filter.copy(status = initialStatus)
        // Opened from Home: use the same date range as the Home screen.
        arguments?.getString(ARG_FROM)?.let { f ->
            periodStart = java.time.LocalDate.parse(f)
            periodEnd = java.time.LocalDate.parse(arguments?.getString(ARG_TO) ?: f)
            periodLabel = arguments?.getString(ARG_LABEL) ?: periodLabel
        }

        binding.sectionHeader.sectionIcon.setImageResource(R.drawable.ic_calendar)
        binding.sectionHeader.btnFilter.setOnClickListener { showSearch() }
        binding.sectionHeader.sectionTitle.apply {
            textSize = 14f
            setTextColor(androidx.core.content.ContextCompat.getColor(requireContext(), R.color.hage_primary))
            setOnClickListener { showPeriodMenu(it) }
        }
        updatePeriodLabel()
        binding.sectionHeader.btnRefresh.setOnClickListener {
            viewLifecycleOwner.lifecycleScope.launch { refresh() }
        }
        binding.btnCloseInfo.setOnClickListener { binding.infoBanner.visibility = View.GONE }

        adapter = TransactionAdapter { tx ->
            TransactionDetailBottomSheet.newInstance(tx.id).show(parentFragmentManager, "tx_detail")
        }
        binding.recyclerTransactions.layoutManager = LinearLayoutManager(requireContext())
        binding.recyclerTransactions.adapter = adapter

        buildStatusTabs(initialStatus)

        binding.fabAdd.visibility = View.GONE   // New order hidden for now (the dialog stays in the code)
        binding.fabAdd.setOnClickListener {
            NewOrderDialog().apply {
                onDone = { this@TransactionsFragment.viewLifecycleOwner.lifecycleScope.launch { refresh() } }
            }.show(parentFragmentManager, "new_order")
        }

        viewLifecycleOwner.lifecycleScope.launch {
            while (isActive) {
                refresh()
                delay(3000)
            }
        }
    }

    private suspend fun refresh() {
        val list = repo.filterTransactions(filter.copy(todayOnly = false))
            .filter { inPeriod(it.created_at) }
            .filter { searchSender.isBlank() || it.sender.contains(searchSender) }
            .filter { searchRecharge.isBlank() || it.recharge.contains(searchRecharge) }
            .filter { searchService.isBlank() || it.service.equals(searchService, ignoreCase = true) }
        adapter.packages = repo.allPrices()
        adapter.combined = repo.combinedPaid()
        adapter.submitList(list)
        binding.textEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        binding.recyclerTransactions.visibility = if (list.isEmpty()) View.GONE else View.VISIBLE
    }

    /** Icon + label tabs; the selected one is blue with an underline. */
    private fun buildStatusTabs(initial: String) {
        val ctx = requireContext()
        val d = resources.displayMetrics.density
        val tabs = mutableListOf(
            "All" to R.drawable.ic_list,
            "Pending" to R.drawable.ic_form_invoice,
            "Processing" to R.drawable.ic_refresh,
            "Transferred" to R.drawable.ic_save,
            "Refunded" to R.drawable.ic_refresh,
            "Unsuccessful" to R.drawable.ic_close,
            "Blocked" to R.drawable.ic_form_block
        )
        if (tabs.none { it.first == initial }) tabs += initial to R.drawable.ic_list
        val views = mutableListOf<Pair<String, android.widget.LinearLayout>>()
        fun paint() = views.forEach { (label, v) ->
            val on = label == filter.status
            val color = ContextCompat.getColor(ctx, if (on) R.color.hage_primary else R.color.hage_muted)
            (v.getChildAt(0) as android.widget.ImageView).setColorFilter(color)
            (v.getChildAt(1) as android.widget.TextView).setTextColor(color)
            v.getChildAt(2).visibility = if (on) View.VISIBLE else View.INVISIBLE
        }
        tabs.forEach { (label, icon) ->
            val tab = android.widget.LinearLayout(ctx).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                gravity = android.view.Gravity.CENTER_HORIZONTAL
                setPadding(0, (8 * d).toInt(), 0, 0)
                layoutParams = android.widget.LinearLayout.LayoutParams((84 * d).toInt(), android.widget.LinearLayout.LayoutParams.WRAP_CONTENT)
                isClickable = true
                setBackgroundResource(android.R.drawable.list_selector_background)
                addView(android.widget.ImageView(ctx).apply {
                    setImageResource(icon)
                    layoutParams = android.widget.LinearLayout.LayoutParams((20 * d).toInt(), (20 * d).toInt())
                })
                addView(android.widget.TextView(ctx).apply {
                    text = label
                    textSize = 11f
                    maxLines = 1
                    gravity = android.view.Gravity.CENTER
                    layoutParams = android.widget.LinearLayout.LayoutParams(
                        android.widget.LinearLayout.LayoutParams.MATCH_PARENT, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                    setPadding(0, (3 * d).toInt(), 0, (6 * d).toInt())
                })
                addView(View(ctx).apply {
                    setBackgroundColor(ContextCompat.getColor(ctx, R.color.hage_primary))
                    layoutParams = android.widget.LinearLayout.LayoutParams((56 * d).toInt(), (3 * d).toInt())
                })
                setOnClickListener {
                    filter = filter.copy(status = label)
                    paint()
                    viewLifecycleOwner.lifecycleScope.launch { refresh() }
                }
                // Long-press the Pending tab: settle the Pending exchange orders shown as sent-by-hand (no money moves).
                if (label == "Pending") setOnLongClickListener { bulkMarkManual(); true }
            }
            views += label to tab
            binding.statusTabs.addView(tab)
        }
        paint()
    }

    /** Long-press the Pending tab: settle all Pending exchange orders currently shown as sent-by-hand — no money moves. */
    private fun bulkMarkManual() {
        val ids = adapter.currentList.filter {
            it.service == com.wareejiye.system.data.SERVICE_EXCHANGE && it.status == "Pending" &&
                it.hold_reason != com.wareejiye.system.data.HOLD_REFUND
        }.map { it.id }
        val ctx = requireContext()
        if (ids.isEmpty()) {
            android.widget.Toast.makeText(ctx, "No Pending exchange orders in this view", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        com.google.android.material.dialog.MaterialAlertDialogBuilder(ctx)
            .setTitle("Mark ${ids.size} as sent manually?")
            .setMessage("$periodLabel: marks ${ids.size} Pending exchange order(s) as paid outside the system. No money is sent. Use this only if you already paid these customers by hand.")
            .setNegativeButton("Back", null)
            .setPositiveButton("Mark ${ids.size} as sent") { _, _ ->
                viewLifecycleOwner.lifecycleScope.launch {
                    val n = repo.markSentManuallyAll(ids)
                    refresh()
                    android.widget.Toast.makeText(ctx, "$n settled manually — no money sent", android.widget.Toast.LENGTH_LONG).show()
                }
            }.show()
    }

    /** Search by sender / recharge / service (any part of the text). Empty = no filter. */
    private var searchSender = ""
    private var searchRecharge = ""
    private var searchService = ""

    private fun showSearch() = viewLifecycleOwner.lifecycleScope.launch {
        // Service is a dropdown of package services; "All services" clears it.
        val services = listOf("All services") +
            repo.allPrices().map { it.service }.filter { it.isNotBlank() }.distinct().sorted()
        com.wareejiye.system.ui.dialogs.FormDialogFragment.newInstance(
            "Filter transactions",
            listOf("Sender", "Recharge", "Service"),
            listOf(searchSender, searchRecharge, searchService.ifBlank { "All services" }),
            dropdowns = mapOf(2 to services)
        ).apply {
            onSave = { v ->
                val host = this@TransactionsFragment
                host.searchSender = v[0].trim()
                host.searchRecharge = v[1].trim()
                host.searchService = v[2].trim().takeUnless { it == "All services" }.orEmpty()
                host.markSearchActive()
                host.viewLifecycleOwner.lifecycleScope.launch { host.refresh() }
            }
        }.show(parentFragmentManager, "tx_search")
    }

    /** Filter icon turns teal while a search is active. */
    private fun markSearchActive() {
        val active = searchSender.isNotBlank() || searchRecharge.isNotBlank() || searchService.isNotBlank()
        binding.sectionHeader.btnFilter.setColorFilter(
            androidx.core.content.ContextCompat.getColor(
                requireContext(), if (active) R.color.hage_primary else R.color.hage_on_surface_variant
            )
        )
    }

    /** Date period for the list (inclusive). Defaults to today. */
    private var periodStart: java.time.LocalDate = java.time.LocalDate.now().withDayOfMonth(1)   // default: this month
    private var periodEnd: java.time.LocalDate = java.time.LocalDate.now()
    private var periodLabel = "This month"

    private fun inPeriod(iso: String): Boolean = try {
        val d = java.time.Instant.parse(iso).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
        !d.isBefore(periodStart) && !d.isAfter(periodEnd)
    } catch (_: Exception) {
        false
    }

    private fun updatePeriodLabel() {
        binding.sectionHeader.sectionTitle.text = "$periodLabel ▾"
    }

    private fun setPeriod(start: java.time.LocalDate, end: java.time.LocalDate, label: String) {
        periodStart = start; periodEnd = end; periodLabel = label
        updatePeriodLabel()
        viewLifecycleOwner.lifecycleScope.launch { refresh() }
    }

    private fun showPeriodMenu(anchor: View) {
        val today = java.time.LocalDate.now()
        val popup = android.widget.PopupMenu(requireContext(), anchor)
        listOf("Today", "Yesterday", "Last 7 days", "This month", "Last month", "Pick a day or range…")
            .forEachIndexed { i, o -> popup.menu.add(0, i, i, o) }
        com.wareejiye.system.ui.SomaliText.translateMenu(popup.menu, requireContext())
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                0 -> setPeriod(today, today, "Today")
                1 -> today.minusDays(1).let { setPeriod(it, it, "Yesterday") }
                2 -> setPeriod(today.minusDays(6), today, "Last 7 days")
                3 -> setPeriod(today.withDayOfMonth(1), today, "This month")
                4 -> today.minusMonths(1).let { m ->
                    setPeriod(m.withDayOfMonth(1), m.withDayOfMonth(m.lengthOfMonth()),
                        java.time.format.DateTimeFormatter.ofPattern("MMMM").format(m))
                }
                5 -> {
                    val picker = com.google.android.material.datepicker.MaterialDatePicker.Builder.dateRangePicker()
                        .setTitleText("Select day or range").build()
                    picker.addOnPositiveButtonClickListener { sel ->
                        val z = java.time.ZoneOffset.UTC
                        val a = java.time.Instant.ofEpochMilli(sel.first).atZone(z).toLocalDate()
                        val b = java.time.Instant.ofEpochMilli(sel.second ?: sel.first).atZone(z).toLocalDate()
                        val f = java.time.format.DateTimeFormatter.ofPattern("d MMM")
                        setPeriod(a, b, if (a == b) f.format(a) else "${f.format(a)} – ${f.format(b)}")
                    }
                    picker.show(parentFragmentManager, "tx_period")
                }
            }
            true
        }
        popup.show()
    }

    companion object {
        private const val ARG_STATUS = "status"
        private const val ARG_FROM = "from"
        private const val ARG_TO = "to"
        private const val ARG_LABEL = "label"
        fun newInstance(status: String, from: java.time.LocalDate? = null, to: java.time.LocalDate? = null, label: String? = null) =
            TransactionsFragment().apply {
                arguments = Bundle().apply {
                    putString(ARG_STATUS, status)
                    if (from != null) { putString(ARG_FROM, from.toString()); putString(ARG_TO, (to ?: from).toString()); putString(ARG_LABEL, label) }
                }
            }
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }
}
