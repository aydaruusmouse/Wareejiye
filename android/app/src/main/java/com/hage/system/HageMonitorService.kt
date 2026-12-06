package com.hage.system

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.hage.system.moduleA.InboxReplay
import com.hage.system.moduleA.SmsPaymentReader
import com.hage.system.moduleB.BundleTransferEngine
import com.hage.system.data.HageRepository
import com.hage.system.ussd.SecurePrefs
import com.hage.system.ussd.UssdPinBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Foreground service running Module A (SMS poll) and Module B (bundle USSD dispatch),
 * same pattern as SARIF_XALIYE [BalanceMonitorService].
 */
class HageMonitorService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loopJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        val prefs = SecurePrefs(this)
        UssdPinBridge.applyRuntimeUssdTimings(prefs)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIFICATION_ID, buildNotification(getString(R.string.notify_text)))
        loopJob?.cancel()
        loopJob = scope.launch { runLoop() }
        return START_STICKY
    }

    override fun onDestroy() {
        loopJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    private suspend fun runLoop() {
        val app = application as HageApplication
        val db = app.db
        val smsReader = SmsPaymentReader(db)
        val bundleEngine = BundleTransferEngine(db, this)
        val prefs = SecurePrefs(this)
        val intervalMs = 3000L

        try {
            InboxReplay.replay(this, db)
        } catch (e: Exception) {
            Log.e(TAG, "Inbox replay failed", e)
        }

        while (scope.isActive) {
            try {
                smsReader.pollUnprocessed()
                bundleEngine.pollAndProcess()
                HageRepository(db).cleanupPreOrders()
                com.hage.system.data.BackendSync.syncIfDue(this, db)
                // No payment SMS for a while → wake-up call (Settings → SMS wake-up call). Never during a bundle send.
                com.hage.system.data.SmsWake.checkAndDial(this, db.transactionDao().getAll().any { it.status == "Processing" }) {
                    db.smsDao().getAll().any { !it.processed && com.hage.system.moduleA.isPaymentSender(it.phone) }   // payment came in → hang up
                }
            } catch (e: Exception) {
                Log.e(TAG, "Monitor loop error", e)
            }
            delay(intervalMs)
        }
    }

    private fun createChannel() {
        val mgr = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        mgr.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.notify_channel_name), NotificationManager.IMPORTANCE_LOW)
        )
    }

    private fun buildNotification(text: String): Notification {
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_notification)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val TAG = "HageMonitor"
        private const val CHANNEL_ID = "hage_monitor"
        private const val NOTIFICATION_ID = 42

        fun start(context: Context) {
            context.startForegroundService(Intent(context, HageMonitorService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, HageMonitorService::class.java))
        }
    }
}
