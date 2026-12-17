package com.wareejiye.system.ui.dialogs

import android.content.Context
import android.text.InputType
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.LinearLayout
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.wareejiye.system.R

object FormDialogUi {

    data class FormMeta(
        val subtitle: String,
        val iconRes: Int = R.drawable.ic_form_default,
        val saveLabel: String = "Save"
    )

    fun metaForTitle(title: String): FormMeta = when {
        title.startsWith("Filter", ignoreCase = true) ->
            FormMeta("Leave empty to show everything", R.drawable.ic_filter, "Apply")
        title.contains("customer", ignoreCase = true) && title.contains("block", ignoreCase = true) ->
            FormMeta("Stop payments from this number", R.drawable.ic_form_block, "Block")
        title.startsWith("Edit customer", ignoreCase = true) ->
            FormMeta("Future payments route to the new recharge number", R.drawable.ic_form_person)
        title.contains("customer", ignoreCase = true) ->
            FormMeta("Create a new customer record", R.drawable.ic_form_person)
        title.contains("package", ignoreCase = true) ->
            FormMeta("Bundle pricing and USSD mapping", R.drawable.ic_form_package)
        title.contains("SIM", ignoreCase = true) ->
            FormMeta("Link a SIM to a device route", R.drawable.ic_form_sim)
        title.contains("device", ignoreCase = true) ->
            FormMeta("Register a USSD-capable device", R.drawable.ic_form_device)
        title.contains("order", ignoreCase = true) && title.contains("pre", ignoreCase = true) ->
            FormMeta("Queue bundle before payment arrives", R.drawable.ic_form_order)
        title.contains("order", ignoreCase = true) ->
            FormMeta("Manual bundle transfer", R.drawable.ic_form_order)
        title.contains("invoice", ignoreCase = true) ->
            FormMeta("Record a billing entry", R.drawable.ic_form_invoice)
        title.contains("password", ignoreCase = true) ->
            FormMeta("Use a strong local password", R.drawable.ic_form_lock, "Update password")
        else -> FormMeta("Fill in the details below")
    }

    /** Size the centred form window: 92% wide, at most 85% tall. */
    fun sizeWindow(dialog: android.app.Dialog?) {
        val window = dialog?.window ?: return
        val dm = window.context.resources.displayMetrics
        window.setLayout((dm.widthPixels * 0.92f).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
        window.decorView.post {
            val max = (dm.heightPixels * 0.94f).toInt()
            if (window.decorView.height > max) window.setLayout((dm.widthPixels * 0.92f).toInt(), max)
        }
    }

    /** One field card: icon + UPPERCASE label, then the input. Same look for text fields and dropdowns. */
    /** Puts two already-added fields side by side (half width each), keeping their position in the form. */
    fun pairRow(container: LinearLayout, left: android.view.View, right: android.view.View) {
        val a = left.parent as? android.view.View ?: return
        val b = right.parent as? android.view.View ?: return
        val ia = container.indexOfChild(a); val ib = container.indexOfChild(b)
        if (ia < 0 || ib < 0) return
        container.removeView(a); container.removeView(b)
        val index = minOf(ia, ib).coerceAtMost(container.childCount)   // works even when the two fields are not next to each other
        val gap = container.context.resources.getDimensionPixelSize(R.dimen.space_sm)
        val row = LinearLayout(container.context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val bottom = (a.layoutParams as? ViewGroup.MarginLayoutParams)?.bottomMargin ?: gap
        row.addView(a, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { marginEnd = gap / 2; bottomMargin = bottom })
        row.addView(b, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { marginStart = gap / 2; bottomMargin = bottom })
        container.addView(row, index)
    }

    private fun section(container: LinearLayout, label: String): LinearLayout {
        val ctx = container.context
        val pad = (7 * ctx.resources.displayMetrics.density).toInt()   // compact, Dire-style
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_form_section)
            setPadding(pad, pad, pad, pad)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { bottomMargin = pad }
        }
        card.addView(android.widget.TextView(ctx).apply {
            text = label.uppercase()
            textSize = 9.5f
            letterSpacing = 0.05f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(ctx.getColor(R.color.hage_muted))
            iconForHint(ctx, label)?.mutate()?.let { d ->
                val size = (14 * ctx.resources.displayMetrics.density).toInt()
                d.setBounds(0, 0, size, size)
                d.setTint(ctx.getColor(R.color.hage_muted))
                setCompoundDrawablesRelative(d, null, null, null)
                compoundDrawablePadding = (6 * ctx.resources.displayMetrics.density).toInt()
            }
            setPadding(0, 0, 0, (3 * ctx.resources.displayMetrics.density).toInt())
        })
        container.addView(card)
        return card
    }

    private fun inputBox(ctx: Context, placeholder: String): TextInputLayout =
        TextInputLayout(android.view.ContextThemeWrapper(ctx, R.style.ThemeOverlay_HageFormInput)).apply {
            placeholderText = placeholder
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }

    private fun compact(edit: android.widget.EditText) {
        val d = edit.resources.displayMetrics.density
        edit.setPadding((10 * d).toInt(), (7 * d).toInt(), (10 * d).toInt(), (7 * d).toInt())
    }

    fun addField(
        container: LinearLayout,
        inflater: LayoutInflater,
        hint: String,
        value: String = "",
        inputType: Int = InputType.TYPE_CLASS_TEXT,
        password: Boolean = false
    ): TextInputLayout {
        val ctx = container.context
        val card = section(container, hint)
        val layout = inputBox(ctx, placeholderFor(hint))
        if (password) layout.endIconMode = TextInputLayout.END_ICON_PASSWORD_TOGGLE
        val edit = TextInputEditText(layout.context).apply {
            setText(value)
            textSize = 12.5f
            setTextColor(ctx.getColor(R.color.hage_on_surface))
            this.inputType = if (password) {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            } else {
                inputType
            }
        }
        layout.addView(edit)
        compact(edit)
        card.addView(layout)
        return layout
    }

    /** Read-only field that opens a date picker then a time picker; value "yyyy-MM-dd HH:mm". */
    fun addDateTime(container: LinearLayout, hint: String, value: String, fm: androidx.fragment.app.FragmentManager): TextInputLayout {
        val ctx = container.context
        val card = section(container, hint)
        val layout = inputBox(ctx, "Choose date and time")
        val field = TextInputEditText(layout.context).apply {
            setText(value)
            textSize = 12.5f
            setTextColor(ctx.getColor(R.color.hage_on_surface))
            isFocusable = false
            isCursorVisible = false
            setOnClickListener {
                val fmt = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
                val start = runCatching { java.time.LocalDateTime.parse(text.toString(), fmt) }.getOrNull()
                    ?: java.time.LocalDateTime.now().plusMinutes(10)
                val datePicker = com.google.android.material.datepicker.MaterialDatePicker.Builder.datePicker()
                    .setTitleText(hint)
                    .setSelection(start.toLocalDate().atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli())
                    .build()
                datePicker.addOnPositiveButtonClickListener { millis ->
                    val day = java.time.Instant.ofEpochMilli(millis).atZone(java.time.ZoneOffset.UTC).toLocalDate()
                    val timePicker = com.google.android.material.timepicker.MaterialTimePicker.Builder()
                        .setTimeFormat(com.google.android.material.timepicker.TimeFormat.CLOCK_24H)
                        .setHour(start.hour).setMinute(start.minute)
                        .setTitleText(hint)
                        .build()
                    timePicker.addOnPositiveButtonClickListener {
                        setText(fmt.format(day.atTime(timePicker.hour, timePicker.minute)))
                    }
                    timePicker.show(fm, "time")
                }
                datePicker.show(fm, "date")
            }
        }
        layout.addView(field)
        compact(field)
        card.addView(layout)
        return layout
    }

    fun addDropdown(container: LinearLayout, hint: String, options: List<String>, value: String, searchable: Boolean = false): TextInputLayout {
        val ctx = container.context
        val card = section(container, hint)
        val layout = inputBox(ctx, "Select").apply {
            endIconMode = TextInputLayout.END_ICON_DROPDOWN_MENU
        }
        val field = com.google.android.material.textfield.MaterialAutoCompleteTextView(layout.context).apply {
            textSize = 12.5f; isSingleLine = true; ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(ctx.getColor(R.color.hage_on_surface))
            // Short fixed lists: pick only, no typing. Searchable (e.g. Sender): type to filter the list.
            if (searchable) inputType = InputType.TYPE_CLASS_PHONE
            else { inputType = InputType.TYPE_NULL; keyListener = null; isCursorVisible = false }
            threshold = 0
            setAdapter(android.widget.ArrayAdapter(ctx, android.R.layout.simple_list_item_1, options))
            setText(value, false)
            setOnClickListener { showDropDown() }
            setOnFocusChangeListener { _, focused -> if (focused) showDropDown() }
        }
        layout.addView(field)
        compact(field)
        card.addView(layout)
        return layout
    }

    private fun placeholderFor(hint: String): String = when {
        hint.contains("price", true) || hint.contains("amount", true) || hint.contains("balance", true) -> "ex: 1"
        hint.contains("data", true) -> "ex: 1200"
        hint.contains("SIM", true) || hint.contains("phone", true) || hint.contains("sender", true) ||
            hint.contains("recharge", true) || hint.contains("receive", true) -> "e.g. 63xxxxxxx"
        else -> hint
    }

    private fun iconForHint(ctx: Context, hint: String): android.graphics.drawable.Drawable? {
        val res = when {
            hint.contains("phone", ignoreCase = true) ||
                hint.contains("sender", ignoreCase = true) ||
                hint.contains("recharge", ignoreCase = true) ||
                hint.contains("SIM", ignoreCase = true) ->
                android.R.drawable.ic_menu_call
            hint.contains("name", ignoreCase = true) ->
                android.R.drawable.ic_menu_myplaces
            hint.contains("password", ignoreCase = true) || hint.contains("PIN", ignoreCase = true) ->
                android.R.drawable.ic_lock_idle_lock
            hint.contains("price", ignoreCase = true) ||
                hint.contains("amount", ignoreCase = true) ||
                hint.contains("cost", ignoreCase = true) ->
                android.R.drawable.ic_menu_edit
            hint.contains("service", ignoreCase = true) || hint.contains("USSD", ignoreCase = true) ->
                android.R.drawable.ic_menu_sort_by_size
            hint.contains("provider", ignoreCase = true) || hint.contains("network", ignoreCase = true) ->
                android.R.drawable.ic_menu_compass
            hint.contains("reason", ignoreCase = true) || hint.contains("reference", ignoreCase = true) ->
                android.R.drawable.ic_menu_info_details
            hint.contains("device", ignoreCase = true) || hint.contains("account", ignoreCase = true) ->
                android.R.drawable.ic_menu_manage
            hint.contains("title", ignoreCase = true) ->
                android.R.drawable.ic_menu_agenda
            else -> android.R.drawable.ic_menu_edit
        }
        return ctx.getDrawable(res)
    }

    fun inputTypeForHint(hint: String): Int = when {
        hint.contains("price", ignoreCase = true) ||
            hint.contains("amount", ignoreCase = true) ||
            hint.contains("cost", ignoreCase = true) ->
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        hint.contains("phone", ignoreCase = true) ||
            hint.contains("sender", ignoreCase = true) ||
            hint.contains("recharge", ignoreCase = true) ||
            hint.contains("SIM", ignoreCase = true) ->
            InputType.TYPE_CLASS_PHONE
        else -> InputType.TYPE_CLASS_TEXT
    }
}
