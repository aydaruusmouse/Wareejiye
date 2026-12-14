package com.wareejiye.system.ui.common

import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.os.bundleOf
import androidx.core.widget.NestedScrollView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.button.MaterialButton
import com.wareejiye.system.R
import com.wareejiye.system.ui.StatusColors
import com.wareejiye.system.ui.copyToClipboard

/** One label/value line in a [DetailSheet]. */
data class DetailRow(val label: String, val value: String, val copyable: Boolean = false)

/**
 * Read-only record sheet used by the console (customer, customer package, manage package):
 * title + status pill, label/value rows, and action buttons along the bottom.
 */
class DetailSheet : BottomSheetDialogFragment() {
    /** Called with the index of the tapped action; the sheet dismisses itself first. */
    var onAction: (Int) -> Unit = {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NORMAL, R.style.Theme_HageSystem_BottomSheet)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val ctx = requireContext()
        val args = requireArguments()
        val pad = resources.getDimensionPixelSize(R.dimen.space_lg)
        val gap = resources.getDimensionPixelSize(R.dimen.space_sm)

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_sheet_surface)
            setPadding(pad, gap, pad, pad)
        }
        root.addView(View(ctx).apply {
            setBackgroundResource(R.drawable.bg_sheet_handle)
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = pad
            }
        })

        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(ctx).apply {
            text = args.getString(ARG_TITLE)
            textSize = 20f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(ContextCompat.getColor(ctx, R.color.hage_primary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        args.getString(ARG_STATUS)?.takeIf { it.isNotBlank() }?.let { status ->
            header.addView(TextView(ctx).apply {
                text = status
                textSize = 12f
                setPadding(dp(10), dp(4), dp(10), dp(4))
                StatusColors.applyChip(this, chipStatus(status))
            })
        }
        header.addView(ImageButton(ctx).apply {
            setImageResource(R.drawable.ic_close)
            setColorFilter(ContextCompat.getColor(ctx, R.color.hage_on_surface))
            background = null
            setPadding(dp(8), dp(8), dp(8), dp(8))
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginStart = dp(6) }
            contentDescription = "Close"
            setOnClickListener { dismiss() }
        })
        root.addView(header)

        val rows = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, gap, 0, gap)
        }
        val labels = args.getStringArray(ARG_LABELS).orEmpty()
        val values = args.getStringArray(ARG_VALUES).orEmpty()
        val copy = args.getBooleanArray(ARG_COPY) ?: BooleanArray(labels.size)
        labels.forEachIndexed { i, label ->
            val row = inflater.inflate(R.layout.item_detail_row, rows, false)
            val value = values.getOrNull(i).orEmpty()
            row.findViewById<TextView>(R.id.textLabel).text = label
            row.findViewById<TextView>(R.id.textValue).text = value.ifBlank { "—" }
            if (copy.getOrElse(i) { false } && value.isNotBlank()) {
                row.findViewById<ImageButton>(R.id.btnCopy).apply {
                    visibility = View.VISIBLE
                    setOnClickListener { copyToClipboard(ctx, label, value) }
                }
            }
            rows.addView(row)
            if (i < labels.size - 1) rows.addView(divider())
        }
        root.addView(rows)

        val actions = args.getStringArray(ARG_ACTIONS).orEmpty()
        val destructive = args.getIntArray(ARG_DESTRUCTIVE)?.toSet().orEmpty()
        if (actions.isNotEmpty()) {
            val bar = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            actions.forEachIndexed { i, label ->
                val danger = i in destructive
                val button = MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                    text = label
                    isAllCaps = false
                    val color = ContextCompat.getColor(ctx, if (danger) R.color.status_failed else R.color.hage_primary)
                    setTextColor(color)
                    strokeColor = android.content.res.ColorStateList.valueOf(color)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (i > 0) marginStart = gap
                    }
                    setOnClickListener {
                        dismiss()
                        onAction(i)
                    }
                }
                bar.addView(button)
            }
            root.addView(bar)
        }

        return NestedScrollView(ctx).apply { addView(root) }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        // Callbacks are not restored after a configuration change, so don't leave dead buttons on screen.
        if (savedInstanceState != null) dismiss()
    }

    override fun onStart() {
        super.onStart()
        val sheet = dialog?.findViewById<FrameLayout>(com.google.android.material.R.id.design_bottom_sheet) ?: return
        BottomSheetBehavior.from(sheet).apply {
            state = BottomSheetBehavior.STATE_EXPANDED
            skipCollapsed = true
        }
    }

    private fun divider() = View(requireContext()).apply {
        setBackgroundColor(ContextCompat.getColor(context, R.color.hage_card_stroke))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    /** Maps record states onto the transaction status palette. */
    private fun chipStatus(status: String) = when (status) {
        "Active", "Enabled" -> "Successful"
        "Disabled", "Inactive" -> "Blocked"
        else -> status
    }

    companion object {
        private const val ARG_TITLE = "title"
        private const val ARG_STATUS = "status"
        private const val ARG_LABELS = "labels"
        private const val ARG_VALUES = "values"
        private const val ARG_COPY = "copy"
        private const val ARG_ACTIONS = "actions"
        private const val ARG_DESTRUCTIVE = "destructive"

        fun newInstance(
            title: String,
            status: String?,
            rows: List<DetailRow>,
            actions: List<String> = emptyList(),
            destructive: Set<Int> = emptySet()
        ) = DetailSheet().apply {
            arguments = bundleOf(
                ARG_TITLE to title,
                ARG_STATUS to status,
                ARG_LABELS to rows.map { it.label }.toTypedArray(),
                ARG_VALUES to rows.map { it.value }.toTypedArray(),
                ARG_COPY to rows.map { it.copyable }.toBooleanArray(),
                ARG_ACTIONS to actions.toTypedArray(),
                ARG_DESTRUCTIVE to destructive.toIntArray()
            )
        }
    }
}
