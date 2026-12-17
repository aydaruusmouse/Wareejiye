package com.wareejiye.system.ui.more

import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.fragment.app.Fragment
import com.wareejiye.system.R

/** App support contacts. Fill these in to show the cards; blank ones stay hidden. */
object SupportInfo {
    /** Set in the portal (Configuration → General → Support channels), saved at sync; these are the defaults. */
    private fun get(key: String, def: String): String =
        com.wareejiye.system.HageApplication.instance.getSharedPreferences("wareejiye_support", android.content.Context.MODE_PRIVATE)
            .getString(key, def).orEmpty()
    val PHONE get() = get("support_phone", "+252639666639")
    val WHATSAPP get() = get("support_whatsapp", "+252656265990")
    val EMAIL get() = get("support_email", "")

    fun save(ctx: android.content.Context, account: org.json.JSONObject) {
        if (!account.has("support_phone")) return
        ctx.getSharedPreferences("wareejiye_support", android.content.Context.MODE_PRIVATE).edit()
            .putString("support_phone", account.optString("support_phone"))
            .putString("support_whatsapp", account.optString("support_whatsapp"))
            .putString("support_email", account.optString("support_email")).apply()
    }
}

/** "Need help?" popup used on Sign in / Create account / Setup: WhatsApp · Call · Email. */
object SupportDialog {
    fun show(ctx: android.content.Context) {
        val d = ctx.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(4), dp(20), dp(8)) }
        col.addView(TextView(ctx).apply {
            text = "Our team helps with sign-in, passwords and setup."
            textSize = 13f; setTextColor(ctx.getColor(R.color.hage_muted)) })
        lateinit var dlg: androidx.appcompat.app.AlertDialog
        fun channel(icon: String, title: String, value: String, intent: () -> Intent) {
            if (value.isBlank()) return
            col.addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.bg_card); setPadding(dp(14), dp(12), dp(12), dp(12))
                isClickable = true
                setOnClickListener { runCatching { ctx.startActivity(intent()) }; dlg.dismiss() }
                addView(TextView(ctx).apply { text = icon; textSize = 20f })
                addView(LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, 0, 0)
                    addView(TextView(ctx).apply { text = title; textSize = 12f; setTextColor(ctx.getColor(R.color.hage_muted)) })
                    addView(TextView(ctx).apply { text = value; textSize = 15f; setTypeface(typeface, Typeface.BOLD)
                        setTextColor(ctx.getColor(R.color.hage_on_surface)) })
                }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(TextView(ctx).apply { text = "›"; textSize = 22f; setTextColor(ctx.getColor(R.color.hage_muted)) })
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        }
        channel("💬", "WhatsApp", SupportInfo.WHATSAPP) {
            Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/" + SupportInfo.WHATSAPP.filter { it.isDigit() })) }
        channel("📞", "Call", SupportInfo.PHONE) { Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + SupportInfo.PHONE)) }
        channel("✉️", "Email", SupportInfo.EMAIL) { Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:" + SupportInfo.EMAIL)) }
        dlg = com.google.android.material.dialog.MaterialAlertDialogBuilder(ctx)
            .setTitle("Contact support").setView(col).setNegativeButton("Close", null).create()
        dlg.show()
    }
}

class SupportFragment : Fragment() {
    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val ctx = requireContext()
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val root = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(16), dp(16), dp(24)) }

        // Hero card
        root.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundResource(R.drawable.bg_card); setPadding(dp(20), dp(24), dp(20), dp(24))
            addView(TextView(ctx).apply {
                text = "D"; textSize = 26f; gravity = Gravity.CENTER; setTypeface(typeface, Typeface.BOLD)
                setTextColor(ctx.getColor(android.R.color.white))
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(ctx.getColor(R.color.hage_primary)) }
            }, LinearLayout.LayoutParams(dp(60), dp(60)))
            addView(TextView(ctx).apply {
                text = getString(R.string.app_name); textSize = 20f; setTypeface(typeface, Typeface.BOLD)
                setTextColor(ctx.getColor(R.color.hage_on_surface)); setPadding(0, dp(12), 0, 0)
            })
            addView(TextView(ctx).apply {
                text = "We're here to help with orders, payments and bundles."; textSize = 13f; gravity = Gravity.CENTER
                setTextColor(ctx.getColor(R.color.hage_muted)); setPadding(0, dp(4), 0, 0)
            })
        }, LinearLayout.LayoutParams(-1, -2))

        fun channel(icon: String, title: String, value: String, intent: () -> Intent) {
            if (value.isBlank()) return
            if (value.isBlank()) return
            root.addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.bg_card); setPadding(dp(16), dp(14), dp(16), dp(14))
                isClickable = true; setOnClickListener { runCatching { startActivity(intent()) } }
                addView(TextView(ctx).apply { text = icon; textSize = 20f; gravity = Gravity.CENTER },
                    LinearLayout.LayoutParams(dp(40), dp(40)))
                addView(LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, 0, 0)
                    addView(TextView(ctx).apply { text = title; textSize = 12f; setTextColor(ctx.getColor(R.color.hage_muted)) })
                    addView(TextView(ctx).apply { text = value; textSize = 15f; setTypeface(typeface, Typeface.BOLD)
                        setTextColor(ctx.getColor(R.color.hage_on_surface)) })
                }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(TextView(ctx).apply { text = "›"; textSize = 22f; setTextColor(ctx.getColor(R.color.hage_muted)) })
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        }
        channel("💬", "WhatsApp", SupportInfo.WHATSAPP) {
            Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/" + SupportInfo.WHATSAPP.filter { it.isDigit() })) }
        channel("📞", "Call", SupportInfo.PHONE) { Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + SupportInfo.PHONE)) }
        channel("✉️", "Email", SupportInfo.EMAIL) { Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:" + SupportInfo.EMAIL)) }

        if (listOf(SupportInfo.PHONE, SupportInfo.WHATSAPP, SupportInfo.EMAIL).all { it.isBlank() }) {
            root.addView(TextView(ctx).apply {
                text = "Contact details coming soon."; textSize = 13f; gravity = Gravity.CENTER
                setTextColor(ctx.getColor(R.color.hage_muted)); setPadding(0, dp(20), 0, 0)
            }, LinearLayout.LayoutParams(-1, -2))
        }
        return ScrollView(ctx).apply { addView(root) }
    }
}
