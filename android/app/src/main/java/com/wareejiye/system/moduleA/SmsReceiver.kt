package com.wareejiye.system.moduleA

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import android.util.Log
import com.wareejiye.system.HageApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class SmsReceiver : BroadcastReceiver() {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  override fun onReceive(context: Context, intent: Intent) {
    if (Telephony.Sms.Intents.SMS_RECEIVED_ACTION != intent.action) return
    val app = context.applicationContext as? HageApplication ?: return
    val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return
    val subId = intent.getIntExtra(
      "android.telephony.extra.SUBSCRIPTION_INDEX",
      intent.getIntExtra("subscription", -1)
    )
    val pending = goAsync()

    scope.launch {
      try {
        val body = messages.joinToString("") { it.displayMessageBody.orEmpty() }
        val sender = messages.firstOrNull()?.displayOriginatingAddress.orEmpty()
        val millis = messages.firstOrNull()?.timestampMillis ?: System.currentTimeMillis()
        // Worker-style instant session renew: the session lives on the server now, so relay the OTP
        // code to it the moment it arrives (the server uses it only while a login is waiting).
        runCatching {
            if (com.wareejiye.system.data.merchant.BackendMerchant.isConfiguredCached(context)) {
                com.wareejiye.system.data.merchant.MerchantOtp.extract(body)?.let { code ->
                    com.wareejiye.system.data.merchant.BackendMerchant.relayOtp(context, code, millis)
                }
            }
        }
        InboxReplay.ingest(context, app.db, sender, body, millis, subId)
        Log.i("HageSmsReceiver", "Processed SMS from $sender sub=$subId")
      } finally {
        pending.finish()
      }
    }
  }
}
