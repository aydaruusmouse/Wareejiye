package com.wareejiye.system.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.wareejiye.system.HageApplication
import com.wareejiye.system.moduleA.InboxReplay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Debug-only: feeds a fake SMS through the same path as a real one.
 *   adb shell am broadcast -a com.wareejiye.system.TEST_SMS -n com.wareejiye.system/.debug.TestSmsReceiver \
 *     --es from 222 --es body "..." [--ei sub 1]
 */
class TestSmsReceiver : BroadcastReceiver() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as? HageApplication ?: return
        val from = intent.getStringExtra("from") ?: "222"
        val body = intent.getStringExtra("body").orEmpty()
        val sub = intent.getIntExtra("sub", -1)
        val pending = goAsync()
        scope.launch {
            try {
                Log.i("HageTestSms", "Injecting test SMS from=$from sub=$sub")
                InboxReplay.ingest(context, app.db, from, body, System.currentTimeMillis(), sub)
            } finally {
                pending.finish()
            }
        }
    }
}
