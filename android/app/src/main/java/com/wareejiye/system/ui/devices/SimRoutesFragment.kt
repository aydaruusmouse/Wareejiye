package com.wareejiye.system.ui.devices

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CompoundButton
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.switchmaterial.SwitchMaterial
import com.wareejiye.system.HageApplication
import com.wareejiye.system.R
import com.wareejiye.system.data.HageRepository
import com.wareejiye.system.data.SimRouteEntity
import com.wareejiye.system.ui.formatMoney
import com.wareejiye.system.ui.common.ListHeader
import com.wareejiye.system.ui.dialogs.DialogForms
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** SIM list. "Assign SIM routes" and "Register SIMs" tabs share it (RegisterSimsFragment sets the title). */
open class SimRoutesFragment : Fragment() {
    private lateinit var recycler: RecyclerView
    private val adapter = RouteAdapter()
    private var query = ""
    protected open val headerTitle = "MANAGE SIM"

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val root = inflater.inflate(R.layout.layout_fab_host, container, false)
        recycler = RecyclerView(requireContext()).apply {
            layoutManager = LinearLayoutManager(context)
            adapter = this@SimRoutesFragment.adapter
            setPadding(30, 12, 30, 220)
            clipToPadding = false
        }
        root.findViewById<ViewGroup>(R.id.contentContainer).addView(recycler)
        return root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val repo = HageRepository((requireActivity().application as HageApplication).db)
        suspend fun reload() {
            adapter.items = repo.allSimRoutes().filter { ListHeader.matches(it, query) }
            adapter.notifyDataSetChanged()
        }
        ListHeader.attach(this, view, headerTitle,
            // Refresh dials *999# on each enabled SIM and saves the reseller balance it reads.
            // Header refresh only reloads the list; each SIM has its own 🔄 to check its balance.
            onRefresh = { viewLifecycleOwner.lifecycleScope.launch { reload() } },
            onQuery = { q -> query = q; viewLifecycleOwner.lifecycleScope.launch { reload() } })
        view.findViewById<View>(R.id.listHeader)?.findViewById<View>(R.id.btnRefresh)?.visibility = View.GONE   // each SIM has its own refresh
        view.findViewById<View>(R.id.fab).setOnClickListener {
            DialogForms.registerSim(requireContext(), repo) { viewLifecycleOwner.lifecycleScope.launch { reload() } }
                .show(parentFragmentManager, "reg_sim")
        }
        // Per-SIM refresh: dials *999# on that SIM only (Somtel reseller SIMs).
        adapter.onRefresh = { route ->
            viewLifecycleOwner.lifecycleScope.launch {
                val ctx = requireContext()
                // Telesom (ZAAD) SIM: reads the Dollar / Shilling wallet balances shown on Home.
                if (route.network.equals("Telesom", true)) {
                    android.widget.Toast.makeText(ctx, "Checking ZAAD balance on ${route.sim_no}…", android.widget.Toast.LENGTH_SHORT).show()
                    val msg = com.wareejiye.system.data.WalletBalanceCheck.refresh(ctx, route)
                    com.wareejiye.system.data.WalletBalance.slsh(ctx)?.let { repo.saveSimRoute(route.copy(balance = it.amount)) }
                    if (isAdded) android.widget.Toast.makeText(ctx, "SIM ${route.sim_no}: $msg", android.widget.Toast.LENGTH_LONG).show()
                    reload(); return@launch
                }
                android.widget.Toast.makeText(ctx, "Checking SIM ${route.sim_no} (*999#)…", android.widget.Toast.LENGTH_SHORT).show()
                val (balance, reply) = com.wareejiye.system.moduleB.BundleUssdDispatcher.checkResellerBalance(ctx, route)
                if (balance != null) repo.saveSimRoute(route.copy(balance = balance))
                android.widget.Toast.makeText(ctx,
                    if (balance != null) "SIM ${route.sim_no}: balance $balance"
                    else "SIM ${route.sim_no}: could not read *999# reply — ${reply.ifBlank { "no reply" }.take(80)}",
                    android.widget.Toast.LENGTH_LONG).show()
                reload()
            }
        }
        adapter.onToggle = { id, enabled ->
            viewLifecycleOwner.lifecycleScope.launch { repo.toggleSimRoute(id, enabled) }
        }
        adapter.onEdit = { r ->
            DialogForms.editSimRoute(requireContext(), repo, r) { viewLifecycleOwner.lifecycleScope.launch { reload() } }
                .show(parentFragmentManager, "edit_route")
        }
        adapter.onDelete = { r ->
            com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext())
                .setTitle("Delete SIM ${r.sim_no}?")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Delete") { _, _ ->
                    viewLifecycleOwner.lifecycleScope.launch { repo.deleteSimRoute(r.id); reload() }
                }.show()
        }
        viewLifecycleOwner.lifecycleScope.launch {
            while (isActive) {
                reload()
                delay(3000)
            }
        }
    }

    private class RouteAdapter : RecyclerView.Adapter<RouteVH>() {
        var items = listOf<SimRouteEntity>()
        var onToggle: (String, Boolean) -> Unit = { _, _ -> }
        var onEdit: (SimRouteEntity) -> Unit = {}
        var onDelete: (SimRouteEntity) -> Unit = {}
        var onRefresh: (SimRouteEntity) -> Unit = {}

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RouteVH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_sim_route, parent, false)
            return RouteVH(v)
        }

        override fun getItemCount() = items.size

        override fun onBindViewHolder(holder: RouteVH, position: Int) {
            val r = items[position]
            holder.sim.text = r.sim_no
            holder.network.text = if (r.network.equals("Telesom", true)) "Telesom" else "Somtel"
            holder.service.text = r.service
            holder.balance.text = formatMoney(r.balance)
            (holder.pin.parent as? View)?.visibility = View.GONE   // PINs are only in Settings → Security
            holder.toggle.setOnCheckedChangeListener(null)
            holder.toggle.isChecked = r.enabled
            holder.toggle.setOnCheckedChangeListener { _: CompoundButton, checked ->
                onToggle(r.id, checked)
            }
            // Telesom is the wallet SIM (no reseller *999# balance), so only Somtel SIMs get a refresh button.
            val telesom = r.network.equals("Telesom", true)
            holder.refresh.visibility = if (telesom) View.GONE else View.VISIBLE
            holder.refresh.setOnClickListener { onRefresh(r) }
            holder.itemView.setOnClickListener { onEdit(r) }
            holder.itemView.setOnLongClickListener { onDelete(r); true }
        }
    }

    private class RouteVH(view: View) : RecyclerView.ViewHolder(view) {
        val sim: TextView = view.findViewById(R.id.textSimNo)
        val network: TextView = view.findViewById(R.id.textNetwork)
        val service: TextView = view.findViewById(R.id.textService)
        val balance: TextView = view.findViewById(R.id.textBalance)
        val pin: TextView = view.findViewById(R.id.textPin)
        val toggle: SwitchMaterial = view.findViewById(R.id.switchEnabled)
        val refresh: View = view.findViewById(R.id.btnRefreshSim)
    }
}
