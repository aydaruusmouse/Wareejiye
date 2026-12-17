package com.wareejiye.system.ui.dialogs

import android.os.Bundle
import kotlinx.coroutines.launch
import androidx.lifecycle.lifecycleScope
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.Toast
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.textfield.TextInputLayout
import com.wareejiye.system.R
import com.wareejiye.system.data.TransactionFilter
import com.wareejiye.system.databinding.DialogFilterSheetBinding
import com.wareejiye.system.databinding.DialogFormSheetBinding
import com.wareejiye.system.ussd.OperatorPrefs

/** Named bottom-sheet form — required for FragmentManager.show(). */
class FormDialogFragment : androidx.appcompat.app.AppCompatDialogFragment() {
    var onSave: (List<String>) -> Unit = {}
    /** Called after an order form's save finishes (see DialogForms.orderForm). */
    var onFormDone: () -> Unit = {}
    /** When set, a red "Delete" button shows under Save / Cancel (asks to confirm first). */
    var onDelete: (() -> Unit)? = null
    var deleteMessage: String = "Delete this item?"

    private var _binding: DialogFormSheetBinding? = null
    private val binding get() = _binding!!
    private val fields = mutableListOf<TextInputLayout>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NO_TITLE, R.style.HageFormDialog)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = DialogFormSheetBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val title = requireArguments().getString(ARG_TITLE).orEmpty()
        val hints = requireArguments().getStringArray(ARG_HINTS)?.toList().orEmpty()
        val defaults = requireArguments().getStringArray(ARG_DEFAULTS)?.toList().orEmpty()
        val meta = FormDialogUi.metaForTitle(title)

        binding.dialogTitle.text = title
        binding.dialogSubtitle.text = meta.subtitle
        binding.dialogSubtitle.isVisible = meta.subtitle.isNotBlank()
        binding.dialogIcon.setImageResource(meta.iconRes)
        binding.btnSave.text = meta.saveLabel

        hints.forEachIndexed { i, hint ->
            if (hint.startsWith("Send at")) {
                fields += FormDialogUi.addDateTime(binding.fieldsContainer, hint, defaults.getOrNull(i).orEmpty(), childFragmentManager)
                return@forEachIndexed
            }
            val options = requireArguments().getStringArray("$ARG_OPTIONS$i")
            if (options != null) {
                fields += FormDialogUi.addDropdown(binding.fieldsContainer, hint, options.toList(), defaults.getOrNull(i).orEmpty())
                return@forEachIndexed
            }
            val field = FormDialogUi.addField(
                container = binding.fieldsContainer,
                inflater = layoutInflater,
                hint = hint,
                value = defaults.getOrNull(i).orEmpty(),
                inputType = FormDialogUi.inputTypeForHint(hint),
                password = hint.contains("password", ignoreCase = true) ||
                    hint.contains("PIN", ignoreCase = true)
            )
            fields += field
        }

        // "Auto send" is an On/Off slider; the hidden field keeps "On" / "Off" for onSave.
        hints.forEachIndexed { i, h ->
            if (!h.equals("Auto send", ignoreCase = true)) return@forEachIndexed
            val f = fields.getOrNull(i) ?: return@forEachIndexed
            f.visibility = View.GONE
            val card = f.parent as? android.view.ViewGroup ?: return@forEachIndexed
            card.addView(com.google.android.material.switchmaterial.SwitchMaterial(requireContext()).apply {
                isChecked = f.editText?.text?.toString() != "Off"
                text = if (isChecked) "On" else "Off"
                setOnCheckedChangeListener { _, on ->
                    text = if (on) "On" else "Off"
                    (f.editText as? android.widget.AutoCompleteTextView)?.setText(if (on) "On" else "Off", false)
                        ?: f.editText?.setText(if (on) "On" else "Off")
                }
            })
        }

        // Provider is never chosen by hand: it is always the data SIM created on SIM Routes.
        hints.forEachIndexed { i, h ->
            if (!h.startsWith("Provider", ignoreCase = true)) return@forEachIndexed
            val f = fields.getOrNull(i) ?: return@forEachIndexed
            (f.editText as? android.widget.AutoCompleteTextView)?.setAdapter(null)
            f.editText?.apply { isEnabled = false; keyListener = null }
            f.endIconMode = com.google.android.material.textfield.TextInputLayout.END_ICON_NONE
            f.helperText = "Data SIM"
            viewLifecycleOwner.lifecycleScope.launch {
                val sim = com.wareejiye.system.HageApplication.instance.db.simRouteDao().getAll()
                    .firstOrNull { it.enabled && !it.network.equals("Telesom", true) }?.sim_no
                if (sim != null) (f.editText as? android.widget.AutoCompleteTextView)?.setText(sim, false) ?: f.editText?.setText(sim)
                else f.helperText = "No data SIM — add one on SIM Routes"
            }
        }

        // Side by side, like Dire: short related fields share a row so the form fits without scrolling.
        val byHint = hints.indices.associate { hints[it].lowercase() to fields.getOrNull(it) }
        fun pair(a: String, b: String) {
            val l = byHint.entries.firstOrNull { it.key.startsWith(a) }?.value
            val r = byHint.entries.firstOrNull { it.key.startsWith(b) }?.value
            if (l != null && r != null) FormDialogUi.pairRow(binding.fieldsContainer, l, r)
        }
        pair("sender", "receive"); pair("auto send", "provider")

        binding.btnSave.setOnClickListener {
            onSave(fields.map { it.editText?.text?.toString().orEmpty() })
            dismiss()
        }
        binding.btnCancel.setOnClickListener { dismiss() }
        binding.btnClose.setOnClickListener { dismiss() }
        onDelete?.let { del ->
            val ctx = requireContext(); val dp = resources.displayMetrics.density
            val btn = com.google.android.material.button.MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = "Delete"
                setTextColor(0xFFDC2626.toInt())
                strokeColor = android.content.res.ColorStateList.valueOf(0xFFDC2626.toInt())
                setOnClickListener {
                    com.google.android.material.dialog.MaterialAlertDialogBuilder(ctx)
                        .setTitle("Delete?").setMessage(deleteMessage)
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Delete") { _, _ -> del(); dismiss() }
                        .show()
                }
            }
            (binding.btnCancel.parent?.parent as? ViewGroup)?.addView(btn, ViewGroup.MarginLayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (50 * dp).toInt()).apply {
                topMargin = (8 * dp).toInt(); marginStart = (16 * dp).toInt(); marginEnd = (16 * dp).toInt(); bottomMargin = (12 * dp).toInt()
            })
        }
    }

    override fun onStart() {
        super.onStart()
        FormDialogUi.sizeWindow(dialog)
    }

    private fun expandSheet() {
        val sheet = dialog?.findViewById<FrameLayout>(com.google.android.material.R.id.design_bottom_sheet)
            ?: return
        sheet.layoutParams.height = ViewGroup.LayoutParams.WRAP_CONTENT
        BottomSheetBehavior.from(sheet).apply {
            state = BottomSheetBehavior.STATE_EXPANDED
            skipCollapsed = true
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        fields.clear()
        _binding = null
    }

    companion object {
        private const val ARG_TITLE = "title"
        private const val ARG_HINTS = "hints"
        private const val ARG_DEFAULTS = "defaults"

        private const val ARG_OPTIONS = "options_"

        /** [dropdowns] maps a field index to its choices; that field becomes a dropdown. */
        fun newInstance(
            title: String,
            hints: List<String>,
            defaults: List<String>? = null,
            dropdowns: Map<Int, List<String>> = emptyMap()
        ): FormDialogFragment =
            FormDialogFragment().apply {
                arguments = bundleOf(
                    ARG_TITLE to title,
                    ARG_HINTS to hints.toTypedArray(),
                    ARG_DEFAULTS to (defaults?.toTypedArray() ?: emptyArray())
                ).apply { dropdowns.forEach { (i, opts) -> putStringArray("$ARG_OPTIONS$i", opts.toTypedArray()) } }
            }
    }
}

class FilterTransactionsDialogFragment : BottomSheetDialogFragment() {
    var onApply: (TransactionFilter) -> Unit = {}

    private var _binding: DialogFilterSheetBinding? = null
    private val binding get() = _binding!!

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NORMAL, R.style.Theme_HageSystem_BottomSheet)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = DialogFilterSheetBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val current = TransactionFilter(
            status = requireArguments().getString(ARG_STATUS, "All"),
            query = requireArguments().getString(ARG_QUERY, ""),
            provider = requireArguments().getString(ARG_PROVIDER, ""),
            todayOnly = requireArguments().getBoolean(ARG_TODAY, true)
        )

        binding.inputSearch.editText?.setText(current.query)
        binding.inputProvider.editText?.setText(current.provider)
        binding.switchToday.isChecked = current.todayOnly

        binding.btnApply.setOnClickListener {
            onApply(
                current.copy(
                    query = binding.inputSearch.editText?.text?.toString().orEmpty(),
                    provider = binding.inputProvider.editText?.text?.toString().orEmpty(),
                    todayOnly = binding.switchToday.isChecked
                )
            )
            dismiss()
        }
        binding.btnCancel.setOnClickListener { dismiss() }
    }

    override fun onStart() {
        super.onStart()
        val sheet = dialog?.findViewById<FrameLayout>(com.google.android.material.R.id.design_bottom_sheet)
            ?: return
        BottomSheetBehavior.from(sheet).state = BottomSheetBehavior.STATE_EXPANDED
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        private const val ARG_STATUS = "status"
        private const val ARG_QUERY = "query"
        private const val ARG_PROVIDER = "provider"
        private const val ARG_TODAY = "today"

        fun newInstance(filter: TransactionFilter): FilterTransactionsDialogFragment =
            FilterTransactionsDialogFragment().apply {
                arguments = bundleOf(
                    ARG_STATUS to filter.status,
                    ARG_QUERY to filter.query,
                    ARG_PROVIDER to filter.provider,
                    ARG_TODAY to filter.todayOnly
                )
            }
    }
}

class ChangePasswordDialogFragment : androidx.appcompat.app.AppCompatDialogFragment() {
    var onSuccess: () -> Unit = {}

    private var _binding: DialogFormSheetBinding? = null
    private val binding get() = _binding!!
    private lateinit var currentField: TextInputLayout
    private lateinit var newField: TextInputLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NO_TITLE, R.style.HageFormDialog)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = DialogFormSheetBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val meta = FormDialogUi.metaForTitle("Change password")

        binding.dialogTitle.text = "Change password"
        binding.dialogSubtitle.text = meta.subtitle
        binding.dialogSubtitle.isVisible = true
        binding.dialogIcon.setImageResource(meta.iconRes)
        binding.btnSave.text = meta.saveLabel

        currentField = FormDialogUi.addField(
            binding.fieldsContainer, layoutInflater, "Current password", password = true
        )
        newField = FormDialogUi.addField(
            binding.fieldsContainer, layoutInflater, "New password", password = true
        )

        binding.btnSave.setOnClickListener {
            val op = OperatorPrefs(requireContext())
            val ok = op.changePassword(
                currentField.editText?.text?.toString().orEmpty(),
                newField.editText?.text?.toString().orEmpty()
            )
            if (ok) {
                onSuccess()
                dismiss()
            } else {
                Toast.makeText(context, "Wrong current password", Toast.LENGTH_SHORT).show()
            }
        }
        binding.btnCancel.setOnClickListener { dismiss() }
        binding.btnClose.setOnClickListener { dismiss() }
    }

    override fun onStart() {
        super.onStart()
        FormDialogUi.sizeWindow(dialog)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
