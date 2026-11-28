package com.hage.system.ui.common

import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import com.hage.system.R
import com.hage.system.ui.dialogs.FormDialogFragment

/**
 * Blue list header used by every list screen: title, red Refresh, orange Filter.
 * Filter opens the shared form with one Search field; an empty search clears the filter.
 */
object ListHeader {
    fun attach(
        fragment: Fragment,
        root: View,
        title: String,
        onRefresh: () -> Unit,
        onQuery: (String) -> Unit
    ) {
        val header = root.findViewById<View>(R.id.listHeader) ?: return
        header.visibility = View.VISIBLE
        val titleView = header.findViewById<TextView>(R.id.sectionTitle)
        titleView.text = title
        var query = ""
        header.findViewById<View>(R.id.btnRefresh).setOnClickListener {
            onRefresh()
            Toast.makeText(fragment.requireContext(), "Refreshed", Toast.LENGTH_SHORT).show()
        }
        header.findViewById<View>(R.id.btnFilter).setOnClickListener {
            FormDialogFragment.newInstance("Filter $title", listOf("Search"), listOf(query)).apply {
                onSave = { values ->
                    query = values.firstOrNull().orEmpty().trim()
                    titleView.text = if (query.isBlank()) title else "$title · $query"
                    onQuery(query)
                }
            }.show(fragment.parentFragmentManager, "list_filter")
        }
    }

    /** Matches any field of a data-class row (its toString lists every field). */
    fun matches(item: Any, query: String): Boolean = query.isBlank() || item.toString().contains(query, ignoreCase = true)
}
