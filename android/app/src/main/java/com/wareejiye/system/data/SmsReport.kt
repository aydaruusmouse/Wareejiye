package com.wareejiye.system.data

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.wareejiye.system.HageApplication
import kotlinx.coroutines.launch

/** Receives Android's "sent" and "delivered" reports for SMS sent by SmsOut and records the status. */
class SmsReport : BroadcastReceiver() {
    companion object {
        const val SENT = "com.wareejiye.system.SMS_SENT"
        const val DELIVERED = "com.wareejiye.system.SMS_DELIVERED"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra("id") ?: return
        val app = context.applicationContext as HageApplication
        val ok = resultCode == Activity.RESULT_OK
        if (!ok) android.util.Log.w("SmsOut", "SMS ${intent.action?.substringAfterLast('_')} failed: resultCode=$resultCode errorCode=${intent.getIntExtra("errorCode", -1)}")
        val pending = goAsync()
        app.appScope.launch {
            try {
                val cur = app.db.smsDao().getAll().firstOrNull { it.id == id }?.direction
                val next = when (intent.action) {
                    SENT -> if (!ok) "outbound-failed" else if (cur == "outbound-pending") "outbound" else null
                    DELIVERED -> if (intent.getBooleanExtra("last", true) && cur != "outbound-failed") "outbound-delivered" else null
                    else -> null
                }
                if (next != null) app.db.smsDao().setDirection(id, next)
            } finally { pending.finish() }
        }
    }
}
