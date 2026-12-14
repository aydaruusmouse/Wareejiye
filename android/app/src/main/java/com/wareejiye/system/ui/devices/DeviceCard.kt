package com.wareejiye.system.ui.devices

import android.content.res.ColorStateList
import android.view.View
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.wareejiye.system.R
import com.wareejiye.system.data.DeviceEntity

/** Binds item_manage_device — shared by the Dashboard device list and the Devices tab. */
fun bindDeviceCard(row: View, d: DeviceEntity) {
    val ctx = row.context
    row.findViewById<TextView>(R.id.textAvatar).text = d.name.firstOrNull()?.uppercaseChar()?.toString() ?: "?"
    row.findViewById<TextView>(R.id.textName).text = d.name
    row.findViewById<TextView>(R.id.textSubtitle).text = d.subtitle
    row.findViewById<TextView>(R.id.textPassword).text = d.password
    row.findViewById<TextView>(R.id.textSim1).text = d.sim1.ifBlank { "—" }
    row.findViewById<TextView>(R.id.textType).text = d.device_type
    row.findViewById<TextView>(R.id.textBalance).text = "${d.battery_percent}%"
    row.findViewById<TextView>(R.id.textOnline).apply {
        text = if (d.online) "Online" else "Offline"
        val fg = if (d.online) R.color.status_success else R.color.status_failed
        val bg = if (d.online) R.color.status_success_bg else R.color.status_failed_bg
        setTextColor(ContextCompat.getColor(ctx, fg))
        backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, bg))
        compoundDrawablesRelative[0]?.mutate()?.setTint(ContextCompat.getColor(ctx, fg))
    }
}
