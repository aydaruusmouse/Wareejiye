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
            com.wareejiye.system.data.Wallets.syncFromSims(requireContext(), (requireActivity().application as HageApplication).db)
            adapter.items = repo.allSimRoutes().filter { com.wareejiye.system.data.Exchange.usable(it.network) && ListHeader.matches(it, query) }
            adapter.notifyDataSetChanged()
        }
        ListHeader.attach(this, view, headerTitle,
            // Refresh dials *999# on each enabled SIM and saves the reseller balance it reads.
            // Header refresh only reloads the list; each SIM has its own 🔄 to check its balance.
            onRefresh = { viewLifecycleOwner.lifecycleScope.launch { reload() } },
            onQuery = { q -> query = q; viewLifecycleOwner.lifecycleScope.launch { reload() } })
        view.findViewById<View>(R.id.listHeader)?.let { h ->
            h.findViewById<View>(R.id.btnRefresh)?.visibility = View.GONE   // each SIM has its own refresh
            h.findViewById<View>(R.id.btnFilter)?.visibility = View.GONE
        }
        view.findViewById<View>(R.id.fab).setOnClickListener {
            DialogForms.registerSim(requireContext(), repo) { viewLifecycleOwner.lifecycleScope.launch { reload() } }
                .show(parentFragmentManager, "reg_sim")
        }
        // Per-SIM refresh: dials *999# on that SIM only (Somtel reseller SIMs).
        adapter.onRefresh = { route ->
            viewLifecycleOwner.lifecycleScope.launch {
                val ctx = requireContext()
                // Runs this number's balance steps (Dollar and Shilling, normal number or merchant) → shown on Home.
                android.widget.Toast.makeText(ctx, "Checking Dollar and Shilling balance on ${route.sim_no}…", android.widget.Toast.LENGTH_SHORT).show()
                val msg = com.wareejiye.system.data.WalletBalanceCheck.refresh(ctx, route)
                com.wareejiye.system.data.WalletBalance.slsh(ctx)?.let { repo.saveSimRoute(route.copy(balance = it.amount)) }
                if (isAdded) android.widget.Toast.makeText(ctx, "SIM ${route.sim_no}: $msg", android.widget.Toast.LENGTH_LONG).show()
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
            val ctx = holder.itemView.context
            val W = com.wareejiye.system.data.Wallets
            holder.service.text = W.roleOf(ctx, r)
            holder.type.text = W.label(W.typeOf(ctx, r.id))
            val usd = com.wareejiye.system.data.WalletBalance.usd(ctx)?.amount
            val slsh = com.wareejiye.system.data.WalletBalance.slsh(ctx)?.amount
            holder.balance.text = if (usd == null && slsh == null) "Tap 🔄" else
                listOfNotNull(usd?.let { "Dollar:  $" + "%,.2f".format(it) }, slsh?.let { "Shilling:  " + "%,.0f".format(it) }).joinToString("\n")
            (holder.pin.parent as? View)?.visibility = View.GONE   // PINs are only in Settings → Security
            holder.toggle.setOnCheckedChangeListener(null)
            holder.toggle.isChecked = r.enabled
            holder.toggle.setOnCheckedChangeListener { _: CompoundButton, checked ->
                onToggle(r.id, checked)
            }
            // Every SIM: refresh runs its Dollar + Shilling balance steps.
            holder.refresh.visibility = View.VISIBLE
            holder.refresh.setOnClickListener { onRefresh(r) }
            holder.itemView.setOnClickListener { onEdit(r) }
            holder.itemView.setOnLongClickListener { onDelete(r); true }
        }
    }

    private class RouteVH(view: View) : RecyclerView.ViewHolder(view) {
        val sim: TextView = view.findViewById(R.id.textSimNo)
        val network: TextView = view.findViewById(R.id.textNetwork)
        val service: TextView = view.findViewById(R.id.textService)
        val type: TextView = view.findViewById(R.id.textType)
        val balance: TextView = view.findViewById(R.id.textBalance)
        val pin: TextView = view.findViewById(R.id.textPin)
        val toggle: SwitchMaterial = view.findViewById(R.id.switchEnabled)
        val refresh: View = view.findViewById(R.id.btnRefreshSim)
    }
}
