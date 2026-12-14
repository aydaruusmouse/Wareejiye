package com.wareejiye.system.ui.devices

import com.wareejiye.system.ui.common.ListHeader
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.wareejiye.system.HageApplication
import com.wareejiye.system.R
import com.wareejiye.system.data.DeviceEntity
import com.wareejiye.system.data.HageRepository
import com.wareejiye.system.ui.copyToClipboard
import com.wareejiye.system.ui.dialogs.DialogForms
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class DevicesFragment : Fragment() {
    private lateinit var recycler: RecyclerView
    private val adapter = DeviceAdapter()

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val root = inflater.inflate(R.layout.layout_fab_host, container, false)
        recycler = RecyclerView(requireContext()).apply {
            layoutManager = LinearLayoutManager(context)
            adapter = this@DevicesFragment.adapter
            setPadding(30, 12, 30, 120)
            clipToPadding = false
        }
        root.findViewById<ViewGroup>(R.id.contentContainer).addView(recycler)
        root.findViewById<FloatingActionButton>(R.id.fab).setOnClickListener {
            val repo = HageRepository((requireActivity().application as HageApplication).db)
            DialogForms.registerDevice(requireContext(), repo) {
                viewLifecycleOwner.lifecycleScope.launch { refresh(repo) }
            }.show(parentFragmentManager, "add_device")
        }
        return root
    }

    private var query = ""

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val headerRepo = HageRepository((requireActivity().application as HageApplication).db)
        ListHeader.attach(this, view, "MANAGE DEVICES",
            onRefresh = { viewLifecycleOwner.lifecycleScope.launch { refresh(headerRepo) } },
            onQuery = { q -> query = q; viewLifecycleOwner.lifecycleScope.launch { refresh(headerRepo) } })
        val repo = HageRepository((requireActivity().application as HageApplication).db)
        adapter.onCopyPassword = { ctx, pwd -> copyToClipboard(ctx, "Password", pwd) }
        adapter.onEdit = { d ->
            DialogForms.editDevice(requireContext(), repo, d) {
                viewLifecycleOwner.lifecycleScope.launch { refresh(repo) }
            }.show(parentFragmentManager, "edit_device")
        }
        adapter.onDelete = { d ->
            com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext())
                .setTitle("Delete ${d.name}?")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Delete") { _, _ ->
                    viewLifecycleOwner.lifecycleScope.launch {
                        withContext(Dispatchers.IO) { repo.deleteDevice(d.id) }
                        refresh(repo)
                    }
                }.show()
        }
        viewLifecycleOwner.lifecycleScope.launch {
            while (isActive) {
                refresh(repo)
                delay(3000)
            }
        }
    }

    private suspend fun refresh(repo: HageRepository) {
        adapter.items = repo.allDevices().filter { ListHeader.matches(it, query) }
        adapter.notifyDataSetChanged()
    }

    private class DeviceAdapter : RecyclerView.Adapter<DeviceVH>() {
        var items = listOf<DeviceEntity>()
        var onCopyPassword: (android.content.Context, String) -> Unit = { _, _ -> }
        var onEdit: (DeviceEntity) -> Unit = {}
        var onDelete: (DeviceEntity) -> Unit = {}

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): DeviceVH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_manage_device, parent, false)
            return DeviceVH(v)
        }

        override fun getItemCount() = items.size

        override fun onBindViewHolder(holder: DeviceVH, position: Int) {
            val d = items[position]
            bindDeviceCard(holder.itemView, d)
            holder.btnCopy.setOnClickListener { onCopyPassword(holder.itemView.context, d.password) }
            holder.itemView.setOnClickListener { onEdit(d) }
            holder.itemView.setOnLongClickListener { onDelete(d); true }
            holder.btnDelete.setOnClickListener { onDelete(d) }
        }
    }

    private class DeviceVH(view: View) : RecyclerView.ViewHolder(view) {
        val btnCopy: View = view.findViewById(R.id.btnCopyPassword)
        val btnDelete: View = view.findViewById(R.id.btnDeleteDevice)
    }
}
