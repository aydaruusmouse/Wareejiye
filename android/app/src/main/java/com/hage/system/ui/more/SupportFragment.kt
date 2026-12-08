package com.hage.system.ui.more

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
import com.hage.system.R

/** App support contacts. Fill these in to show the cards; blank ones stay hidden. */
object SupportInfo {
    const val PHONE = "+252639666639"
    const val WHATSAPP = "+252656265990"
    const val EMAIL = "support@nasiye.net"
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
