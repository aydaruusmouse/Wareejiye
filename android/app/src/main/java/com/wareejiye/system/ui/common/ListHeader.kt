package com.wareejiye.system.ui.common

import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import com.wareejiye.system.R

/**
 * Blue list header used by every list screen: title, red Refresh, orange Filter.
 * Filter opens the shared form with one Search field; an empty search clears the filter.
 */
object ListHeader {
    /** "MANAGE PACKAGES" → "Manage Packages" (short words like SIM stay upper case). */
    fun pretty(title: String): String = title.split(' ').joinToString(" ") { w ->
        if (w.length <= 3 && w.all { it.isUpperCase() }) w else w.lowercase().replaceFirstChar { it.uppercase() }
    }

    /**
     * Page header: Title Case title, Refresh and a Filter button that opens an inline search bar under the header
     * (filters as you type; the ✕ clears it and closes the bar).
     */
    fun attach(
        fragment: Fragment,
        root: View,
        title: String,
        onRefresh: () -> Unit,
        onQuery: (String) -> Unit,
        actionIcon: Int? = null,
        onAction: (() -> Unit)? = null
    ) {
        val header = root.findViewById<View>(R.id.listHeader) ?: return
        header.visibility = View.VISIBLE
        val titleView = header.findViewById<TextView>(R.id.sectionTitle)
        // Optional extra action button (e.g. "Categories"), inserted before Refresh.
        if (actionIcon != null && onAction != null) {
            val refreshBtn = header.findViewById<View>(R.id.btnRefresh)
            (refreshBtn.parent as? android.view.ViewGroup)?.let { row ->
                val ctx0 = fragment.requireContext()
                val btn = android.widget.ImageButton(ctx0).apply {
                    setImageResource(actionIcon)
                    background = refreshBtn.background?.constantState?.newDrawable()?.mutate()
                    setPadding(refreshBtn.paddingLeft, refreshBtn.paddingTop, refreshBtn.paddingRight, refreshBtn.paddingBottom)
                    layoutParams = refreshBtn.layoutParams
                    imageTintList = (refreshBtn as? android.widget.ImageButton)?.imageTintList
                    setOnClickListener { onAction() }
                }
                row.addView(btn, row.indexOfChild(refreshBtn))
            }
        }
        val nice = pretty(title)
        titleView.text = nice
        header.findViewById<View>(R.id.btnRefresh).setOnClickListener {
            onRefresh()
            Toast.makeText(fragment.requireContext(), "Refreshed", Toast.LENGTH_SHORT).show()
        }
        val ctx = fragment.requireContext()
        val d = ctx.resources.displayMetrics.density
        val bar = com.google.android.material.textfield.TextInputLayout(
            android.view.ContextThemeWrapper(ctx, R.style.ThemeOverlay_HageFormInput)
        ).apply {
            visibility = View.GONE
            placeholderText = "Search $nice…"
            startIconDrawable = androidx.core.content.ContextCompat.getDrawable(ctx, R.drawable.ic_search)
            endIconMode = com.google.android.material.textfield.TextInputLayout.END_ICON_CLEAR_TEXT
        }
        val edit = com.google.android.material.textfield.TextInputEditText(bar.context).apply {
            textSize = 14f; isSingleLine = true
            setPadding((12 * d).toInt(), (8 * d).toInt(), (12 * d).toInt(), (8 * d).toInt())
        }
        bar.addView(edit)
        edit.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(e: android.text.Editable?) {
                val q = e?.toString().orEmpty().trim()
                titleView.text = if (q.isBlank()) nice else "$nice · “$q”"
                onQuery(q)
            }
        })
        (header.parent as? android.view.ViewGroup)?.let { parent ->
            val lp = android.widget.LinearLayout.LayoutParams(-1, -2).apply {
                leftMargin = (16 * d).toInt(); rightMargin = (16 * d).toInt(); bottomMargin = (6 * d).toInt()
            }
            parent.addView(bar, parent.indexOfChild(header) + 1, lp)
        }
        header.findViewById<View>(R.id.btnFilter).setOnClickListener {
            val open = bar.visibility != View.VISIBLE
            bar.visibility = if (open) View.VISIBLE else View.GONE
            val imm = ctx.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
            if (open) { edit.requestFocus(); imm?.showSoftInput(edit, 0) }
            else { edit.setText(""); imm?.hideSoftInputFromWindow(edit.windowToken, 0) }
        }
    }

    /** Matches any field of a data-class row (its toString lists every field). */
    fun matches(item: Any, query: String): Boolean = query.isBlank() || item.toString().contains(query, ignoreCase = true)
}
