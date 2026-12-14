package com.wareejiye.system.ui.common

import android.content.Context
import android.graphics.Typeface
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.google.android.material.card.MaterialCardView
import com.wareejiye.system.R
import com.wareejiye.system.ui.StatusColors

/** Small builders for the code-built console screens, styled like the XML cards. */
object Cards {
    fun px(ctx: Context, res: Int) = ctx.resources.getDimensionPixelSize(res)

    fun card(ctx: Context, content: LinearLayout.() -> Unit): MaterialCardView {
        val pad = px(ctx, R.dimen.space_lg)
        return MaterialCardView(ctx).apply {
            setCardBackgroundColor(ContextCompat.getColor(ctx, R.color.hage_card))
            radius = px(ctx, R.dimen.radius_md).toFloat()
            cardElevation = 0f
            strokeColor = ContextCompat.getColor(ctx, R.color.hage_card_stroke)
            strokeWidth = px(ctx, R.dimen.card_stroke)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { bottomMargin = px(ctx, R.dimen.space_sm) }
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(pad, pad, pad, pad)
                content()
            })
        }
    }

    fun section(ctx: Context, text: String) = TextView(ctx).apply {
        this.text = text
        setTextAppearance(R.style.HageSectionLabel)
        val gap = px(ctx, R.dimen.space_md)
        setPadding(0, gap, 0, px(ctx, R.dimen.space_sm))
    }

    fun title(ctx: Context, text: String, colorRes: Int = R.color.hage_primary) = TextView(ctx).apply {
        this.text = text
        textSize = 15f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(ContextCompat.getColor(ctx, colorRes))
    }

    fun body(ctx: Context, text: String, sizeSp: Float = 14f, colorRes: Int = R.color.hage_on_surface) = TextView(ctx).apply {
        this.text = text
        textSize = sizeSp
        setTextColor(ContextCompat.getColor(ctx, colorRes))
    }

    fun muted(ctx: Context, text: String) = body(ctx, text, 12f, R.color.hage_muted)

    fun chip(ctx: Context, text: String, status: String) = TextView(ctx).apply {
        this.text = text
        textSize = 11f
        setTypeface(typeface, Typeface.BOLD)
        setPadding(px(ctx, R.dimen.space_sm), 4, px(ctx, R.dimen.space_sm), 4)
        StatusColors.applyChip(this, status)
    }

    /** Title on the left, optional chip on the right. */
    fun headerRow(ctx: Context, title: String, chipText: String? = null, chipStatus: String = "") =
        LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(title(ctx, title).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            if (chipText != null) addView(chip(ctx, chipText, chipStatus))
        }

    /** "Label ........ value" line. */
    fun statRow(ctx: Context, label: String, value: String, valueColorRes: Int = R.color.hage_on_surface) =
        LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 6, 0, 6)
            addView(body(ctx, label, 14f, R.color.hage_on_surface_variant).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(body(ctx, value, 14f, valueColorRes).apply { setTypeface(typeface, Typeface.BOLD) })
        }

    fun empty(ctx: Context, text: String) = muted(ctx, text).apply {
        setPadding(0, px(ctx, R.dimen.space_sm), 0, px(ctx, R.dimen.space_sm))
    }
}
