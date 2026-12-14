package com.wareejiye.system.ui

import android.graphics.drawable.GradientDrawable
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.wareejiye.system.R

object StatusColors {
    fun bgRes(status: String): Int = when (status) {
        "Pending" -> R.color.status_pending_bg
        "Processing" -> R.color.status_processing_bg
        "Successful", "Transferred" -> R.color.status_success_bg
        "Refunded" -> R.color.status_scheduled_bg
        "Unsuccessful" -> R.color.status_failed_bg
        "Invalid" -> R.color.status_invalid_bg
        "Scheduled" -> R.color.status_scheduled_bg
        "Blocked" -> R.color.status_blocked_bg
        "Cancelled" -> R.color.status_blocked_bg
        else -> R.color.hage_card_stroke
    }

    fun textRes(status: String): Int = when (status) {
        "Pending" -> R.color.status_pending
        "Processing" -> R.color.status_processing
        "Successful", "Transferred" -> R.color.status_success
        "Refunded" -> R.color.status_scheduled
        "Unsuccessful" -> R.color.status_failed
        "Invalid" -> R.color.status_invalid
        "Scheduled" -> R.color.status_scheduled
        "Blocked" -> R.color.status_blocked
        "Cancelled" -> R.color.status_blocked
        else -> R.color.hage_muted
    }

    fun applyChip(view: TextView, status: String) {
        val ctx = view.context
        val bg = ContextCompat.getColor(ctx, bgRes(status))
        val fg = ContextCompat.getColor(ctx, textRes(status))
        view.setTextColor(fg)
        view.background = GradientDrawable().apply {
            cornerRadius = 999f
            setColor(bg)
        }
    }

    /** Solid badge: status colour fill, white text (list cards). */
    fun applySolid(view: TextView, status: String) {
        val ctx = view.context
        view.setTextColor(android.graphics.Color.WHITE)
        view.background = GradientDrawable().apply {
            cornerRadius = 6f * ctx.resources.displayMetrics.density
            setColor(ContextCompat.getColor(ctx, textRes(status)))
        }
    }
}
