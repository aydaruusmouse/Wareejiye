package com.wareejiye.system.ui.customers

import android.content.Context
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.wareejiye.system.HageApplication
import com.wareejiye.system.R
import com.wareejiye.system.ui.StatusColors
import com.wareejiye.system.ui.formatTime
import kotlinx.coroutines.launch

/** Pop-up for one customer number: every transaction (as sender or receiver) and every SMS that mentions it. */
object CustomerHistoryDialog {

    fun show(fragment: Fragment, phone: String) {
        val ctx = fragment.requireContext()
        val db = (fragment.requireActivity().application as HageApplication).db
        fragment.viewLifecycleOwner.lifecycleScope.launch {
            val digits = phone.filter { it.isDigit() }.takeLast(9)
            val txs = db.transactionDao().getAll()
                .filter { it.sender.endsWith(digits) || it.recharge.endsWith(digits) }
                .sortedByDescending { it.created_at }
            val sms = db.smsDao().getAll().filter { it.body.contains(digits) || it.phone.endsWith(digits) }
            val dialog = build(ctx, phone, txs, sms)
            dialog.show()
            // Fill the app width (small side margin).
            dialog.window?.setLayout((ctx.resources.displayMetrics.widthPixels * 0.96).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
            dialog.window?.setBackgroundDrawable(android.graphics.drawable.GradientDrawable().apply {
                setColor(android.graphics.Color.WHITE); cornerRadius = 20 * ctx.resources.displayMetrics.density
            })
        }
    }

    private fun build(
        ctx: Context, phone: String,
        txs: List<com.wareejiye.system.data.TransactionEntity>,
        sms: List<com.wareejiye.system.data.SmsMessageEntity>
    ): AlertDialog {
        val d = ctx.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val root = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

        // Header: number + close icon
        lateinit var dialog: AlertDialog
        root.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(ContextCompat.getColor(ctx, R.color.header_bar))
            setPadding(dp(18), dp(12), dp(8), dp(12))
            addView(TextView(ctx).apply {
                text = "🔍  $phone"
                textSize = 17f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(android.graphics.Color.WHITE)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(ImageButton(ctx).apply {
                setImageResource(R.drawable.ic_close)
                setColorFilter(android.graphics.Color.WHITE)
                background = null
                contentDescription = "Close"
                setPadding(dp(8), dp(8), dp(8), dp(8))
                scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
                setOnClickListener { dialog.dismiss() }
            })
        })

        val body = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }

        // Transactions table
        body.addView(section(ctx, "⇄  TRANSACTIONS — $phone (${txs.size})"))
        body.addView(table(ctx,
            listOf("Sender", "Receiver", "Price", "Status", "Date"),
            txs.map { t ->
                listOf(t.sender, t.recharge.ifBlank { "—" },
                    if (t.currency == "SLSH") "SLSH " + "%,.0f".format(t.price) else "$" + "%,.2f".format(t.price),
                    "#" + t.status, formatTime(t.created_at))
            },
            empty = "No transactions for this number"))

        // SMS inbox
        body.addView(section(ctx, "✉  SMS INBOX — $phone (${sms.size})").apply { setPadding(0, dp(16), 0, dp(6)) })
        body.addView(table(ctx,
            listOf("From", "Message", "Date"),
            sms.map { m -> listOf(m.phone, m.body.replace("\n", " ").take(140), formatTime(m.timestamp)) },
            empty = "No SMS mention this number"))

        root.addView(ScrollView(ctx).apply {
            addView(body)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (ctx.resources.displayMetrics.heightPixels * 0.6).toInt())
        })

        // Close button at the bottom too.
        root.addView(com.google.android.material.button.MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "Close"
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.END; marginEnd = dp(16); bottomMargin = dp(12)
            }
            setOnClickListener { dialog.dismiss() }
        })
        dialog = com.wareejiye.system.ui.SoDialog(ctx).setView(root).create()
        return dialog
    }

    private fun section(ctx: Context, title: String) = TextView(ctx).apply {
        text = title
        textSize = 12f
        letterSpacing = 0.05f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(ContextCompat.getColor(ctx, R.color.brand_plum))
        setPadding(0, 0, 0, (6 * resources.displayMetrics.density).toInt())
    }

    /** Simple scrollable table; cells starting with "#" are status chips. */
    private fun table(ctx: Context, headers: List<String>, rows: List<List<String>>, empty: String): View {
        val d = ctx.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val grid = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val widths = headers.map { h -> when (h) { "Message" -> 260; "Date" -> 150; "Status" -> 110; else -> 100 } }
        fun cell(text: String, w: Int, header: Boolean) = TextView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(dp(w), ViewGroup.LayoutParams.WRAP_CONTENT)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            textSize = if (header) 11f else 13f
            if (header) {
                this.text = text.uppercase()
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(ContextCompat.getColor(ctx, R.color.hage_muted))
            } else if (text.startsWith("#")) {
                val status = text.drop(1)
                this.text = status
                textSize = 11f
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
                StatusColors.applyChip(this, status)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginStart = dp(4); marginEnd = dp(w - 100).coerceAtLeast(dp(4)); topMargin = dp(4); bottomMargin = dp(4)
                }
            } else {
                this.text = text
                setTextColor(ContextCompat.getColor(ctx, R.color.hage_on_surface))
                maxLines = 2
            }
        }
        grid.addView(LinearLayout(ctx).apply {
            setBackgroundColor(ContextCompat.getColor(ctx, R.color.hage_bg))
            headers.forEachIndexed { i, h -> addView(cell(h, widths[i], true)) }
        })
        rows.forEachIndexed { r, row ->
            grid.addView(LinearLayout(ctx).apply {
                gravity = Gravity.CENTER_VERTICAL
                if (r % 2 == 1) setBackgroundColor(0x08000000)
                row.forEachIndexed { i, v -> addView(cell(v, widths[i], false)) }
            })
        }
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_card)
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        if (rows.isEmpty()) card.addView(TextView(ctx).apply {
            text = empty; textSize = 13f
            setPadding(dp(12), dp(14), dp(12), dp(14))
            setTextColor(ContextCompat.getColor(ctx, R.color.hage_muted))
        }) else card.addView(HorizontalScrollView(ctx).apply { addView(grid) })
        return card
    }
}
