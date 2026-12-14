package com.wareejiye.system

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Restarts Modules A & B after reboot; the service replays SMS missed while the device was off. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) HageMonitorService.start(context)
    }
}
