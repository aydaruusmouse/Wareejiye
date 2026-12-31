package com.wareejiye.system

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
import com.wareejiye.system.moduleA.InboxReplay
import com.wareejiye.system.moduleA.SmsPaymentReader
import com.wareejiye.system.moduleB.BundleTransferEngine
import com.wareejiye.system.data.HageRepository
import com.wareejiye.system.ussd.SecurePrefs
import com.wareejiye.system.ussd.UssdPinBridge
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
        registerNetSync()
        // Show the "Sending…" lock over any app + wake the screen while a payout dials (incl. SMS-only in the background).
        com.wareejiye.system.ui.OverlayLock.start(this)
    }

    private var netCb: android.net.ConnectivityManager.NetworkCallback? = null

    /** Internet came back → upload the latest data to the portal right away. */
    private fun registerNetSync() {
        val cm = getSystemService(android.net.ConnectivityManager::class.java) ?: return
        val cb = object : android.net.ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: android.net.Network) {
                scope.launch {
                    delay(3000)
                    val err = runCatching { com.wareejiye.system.data.BackendSync.sync(this@HageMonitorService, (application as HageApplication).db) }.getOrElse { it.message }
                    Log.i("HageSync", "Internet back → sync " + (err ?: "OK"))
                }
            }
        }
        runCatching { cm.registerDefaultNetworkCallback(cb); netCb = cb }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIFICATION_ID, buildNotification(getString(R.string.notify_text)))
        // Never cancel a running loop: it may be in the middle of dialling a bundle.
        if (loopJob?.isActive != true) loopJob = scope.launch { runLoop() }
        return START_STICKY
    }

    override fun onDestroy() {
        loopJob?.cancel()
        netCb?.let { cb -> runCatching { getSystemService(android.net.ConnectivityManager::class.java)?.unregisterNetworkCallback(cb) } }
        scope.cancel()
        super.onDestroy()
    }

    private suspend fun runLoop() {
        val app = application as HageApplication
        val db = app.db
        val smsReader = SmsPaymentReader(db)
        val exchangeEngine = com.wareejiye.system.moduleB.ExchangeEngine(db, this)
        val prefs = SecurePrefs(this)
        val intervalMs = 3000L

        try {
            InboxReplay.replay(this, db)
        } catch (e: Exception) {
            Log.e(TAG, "Inbox replay failed", e)
        }

        // One-time, analysis-only: import this phone's payment SMS back to 18 Dec so the ledgers can
        // rebuild the days of khadar's losses, then sweep both ledgers straight away so the data is ready.
        runCatching { com.wareejiye.system.data.HistoryImport.runOnce(this, db) }.onFailure { Log.e(TAG, "History import failed", it) }
        val skipSlsh = com.wareejiye.system.data.merchant.BackendMerchant.payoutViaMerchant(this)
        runCatching { com.wareejiye.system.data.PayoutLedger.sweep(db, skipSlsh = skipSlsh) }.onFailure { Log.e(TAG, "Payout ledger sweep failed", it) }
        runCatching { com.wareejiye.system.data.ReceiptLedger.sweep(db) }.onFailure { Log.e(TAG, "Receipt ledger sweep failed", it) }

        var lastReplay = System.currentTimeMillis()
        var lastMerchant = 0L
        var lastBatchSync = 0L
        while (scope.isActive) {
            try {
                // Every minute: payment SMS in the inbox from the last 30 minutes that the live receiver missed.
                if (System.currentTimeMillis() - lastReplay > 60_000) {
                    lastReplay = System.currentTimeMillis()
                    runCatching { InboxReplay.replay(this, db, lookbackMs = 30 * 60_000L) }.onFailure { Log.e(TAG, "Inbox check failed", it) }
                    // Keep both ledgers current and re-flag doubles even when no order is pending.
                    val skipSlsh = com.wareejiye.system.data.merchant.BackendMerchant.payoutViaMerchant(this)
                    runCatching { com.wareejiye.system.data.PayoutLedger.sweep(db, skipSlsh = skipSlsh) }.onFailure { Log.e(TAG, "Payout ledger sweep failed", it) }
                    runCatching { com.wareejiye.system.data.ReceiptLedger.sweep(db) }.onFailure { Log.e(TAG, "Receipt ledger sweep failed", it) }
                    // One-time: restore this phone's order history from the server after a reinstall.
                    runCatching { com.wareejiye.system.data.BackendSync.restoreOrdersOnce(this, db) }.onFailure { Log.e(TAG, "Order restore failed", it) }
                }
                // Every 3s: read the merchant Activity Report — verifies/creates money-in orders (the "in"
                // fraud guard), confirms shilling payouts (the "out"), flags doubles, and keeps the session
                // warm. 3s (not instant) because the report is pulled, not pushed like the SMS; the backend
                // caches it ~3s so Verified confirms and Full-merchant detection land in a few seconds.
                if (System.currentTimeMillis() - lastMerchant > 3_000 &&
                    com.wareejiye.system.data.merchant.BackendMerchant.isConfiguredCached(this)) {
                    lastMerchant = System.currentTimeMillis()
                    // Heartbeat whenever the merchant is set up (not only when Online): it keeps the server's
                    // liveness/OTP pacing AND re-syncs the mode, so a Portal flip reaches even an Offline phone
                    // within ~10s.
                    runCatching { com.wareejiye.system.data.merchant.BackendMerchant.heartbeat(this) }.onFailure { Log.e(TAG, "Merchant heartbeat failed", it) }
                    if (com.wareejiye.system.data.merchant.BackendMerchant.isOnline(this)) {
                        // Dollar-in: create orders from incoming CREDIT rows; then reconcile the merchant ledger.
                        runCatching { exchangeEngine.createInFromReport() }.onFailure { Log.e(TAG, "Merchant report create-in failed", it) }
                        runCatching { exchangeEngine.confirmOutFromReport() }.onFailure { Log.e(TAG, "Merchant report confirm failed", it) }
                    }
                    // Stage 3 dry-run (sendMode=DRYRUN): log what the merchant API would send for each real payout. No money.
                    if (com.wareejiye.system.data.merchant.BackendMerchant.sendModeCached(this) == "DRYRUN") {
                        runCatching { exchangeEngine.dryRunRecentPayouts() }.onFailure { Log.e(TAG, "Dry-run payouts failed", it) }
                    }
                }
                smsReader.pollUnprocessed()
                exchangeEngine.pollAndProcess {
                    // After each payout: turn any just-arrived SMS into orders and push progress to the
                    // portal (throttled) so a burst of orders appears one-by-one, not all at the batch's end.
                    smsReader.pollUnprocessed()
                    val nowMs = System.currentTimeMillis()
                    if (com.wareejiye.system.data.BackendSync.isSignedIn(this@HageMonitorService) && nowMs - lastBatchSync > 8000L) {
                        lastBatchSync = nowMs
                        runCatching { com.wareejiye.system.data.BackendSync.sync(this@HageMonitorService, db) }
                    }
                }
                HageRepository(db).cleanupPreOrders()
                com.wareejiye.system.data.BackendSync.syncIfDue(this, db)
                runCatching { com.wareejiye.system.data.SubscriptionNotice.check(this) }   // also offline: expiry passes on the phone
                // No payment SMS for a while → wake-up call (Settings → SMS wake-up call). Never during a bundle send.
                com.wareejiye.system.data.SmsWake.checkAndDial(this, db.transactionDao().getAll().any { it.status == "Processing" }) {
                    db.smsDao().getAll().any { !it.processed && com.wareejiye.system.moduleA.isPaymentSender(it.phone) }   // payment came in → hang up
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
