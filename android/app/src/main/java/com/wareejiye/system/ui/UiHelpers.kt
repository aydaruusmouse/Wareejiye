package com.wareejiye.system.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast

fun copyToClipboard(context: Context, label: String, value: String) {
    if (value.isBlank()) return
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText(label, value))
    Toast.makeText(context, "$label copied", Toast.LENGTH_SHORT).show()
}

fun formatMoney(amount: Double): String = "$${"%,.2f".format(amount)}"

/** Shilling amount without a dollar sign: "SLSH 2,000". */
fun formatSlsh(amount: Double): String = "SLSH " + "%,.0f".format(amount)

/** Amount in the currency it was paid in. */
fun formatPaid(amount: Double, currency: String): String = if (currency == "SLSH") formatSlsh(amount) else formatMoney(amount)

fun formatTime(iso: String?): String {
    if (iso.isNullOrBlank()) return "—"
    return try {
        val instant = java.time.Instant.parse(iso)
        val zdt = instant.atZone(java.time.ZoneId.systemDefault())
        java.time.format.DateTimeFormatter.ofPattern("h:mm:ss a yyyy-MM-dd").format(zdt)
    } catch (_: Exception) {
        iso
    }
}
