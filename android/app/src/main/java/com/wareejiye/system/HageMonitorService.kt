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
    private var watchdogJob: Job? = null

    /**
     * Restarts the monitor loop when it stops beating (frozen on one step). A frozen loop sends nothing and turns
     * no new SMS into orders until the app is killed. One send is capped at 60 s (+ ~30 s housekeeping), so 2 min of silence is a freeze.
     */
    private suspend fun watchdog() {
        while (scope.isActive) {
            delay(15_000)
            val silent = com.wareejiye.system.data.LoopHealth.silentMs()
            if (silent < WATCHDOG_MS) continue
            val step = com.wareejiye.system.data.LoopHealth.step
            Log.e(TAG, "Monitor loop frozen for ${silent / 1000}s at '$step' — restarting it")
            com.wareejiye.system.data.LoopHealth.record(this, "Frozen ${silent / 1000}s at '$step' — loop restarted")
            runCatching { com.wareejiye.system.ussd.UssdAccessibilityService.forceDismissDialog() }
            val old = loopJob
            old?.cancel()
            val stopped = kotlinx.coroutines.withTimeoutOrNull(15_000) { old?.join(); true } == true
            if (!stopped) {
                // Stuck in a call that ignores cancellation (it may still hold the USSD lock): restart the whole
                // app process; START_STICKY brings the service back. Any half-sent order is marked for checking.
                com.wareejiye.system.data.LoopHealth.record(this, "Loop did not stop — app process restarted")
                Log.e(TAG, "Monitor loop did not stop — restarting the process")
                android.os.Process.killProcess(android.os.Process.myPid())
                return
            }
            com.wareejiye.system.data.LoopHealth.beat("restarted")
            loopJob = scope.launch { runLoop() }
        }
    }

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
        if (watchdogJob?.isActive != true) watchdogJob = scope.launch { watchdog() }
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

        com.wareejiye.system.data.LoopHealth.beat("startup")
        com.wareejiye.system.data.DiagLog.info("Service started — app ${BuildConfig.VERSION_NAME}, send switch ${if (com.wareejiye.system.data.SendSwitch.isOn(this)) "ON" else "OFF (" + com.wareejiye.system.data.SendSwitch.offReason(this) + ")"}")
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
        var batchSyncJob: kotlinx.coroutines.Job? = null
        while (scope.isActive) {
            com.wareejiye.system.data.LoopHealth.beat("loop start")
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
                com.wareejiye.system.data.LoopHealth.beat("sending queue")
                exchangeEngine.pollAndProcess {
                    com.wareejiye.system.data.LoopHealth.beat("after an order")
                    // After each payout: turn any just-arrived SMS into orders and push progress to the
                    // portal (throttled) so a burst of orders appears one-by-one, not all at the batch's end.
                    smsReader.pollUnprocessed()
                    val nowMs = System.currentTimeMillis()
                    // In the background: a slow network must not hold up the next payout (it could block up to 20 s+).
                    if (com.wareejiye.system.data.BackendSync.isSignedIn(this@HageMonitorService) && nowMs - lastBatchSync > 8000L &&
                        batchSyncJob?.isActive != true) {
                        lastBatchSync = nowMs
                        batchSyncJob = scope.launch { runCatching { com.wareejiye.system.data.BackendSync.sync(this@HageMonitorService, db) } }
                    }
                }
                HageRepository(db).cleanupPreOrders()
                com.wareejiye.system.data.BackendSync.syncIfDue(this, db, scope)
                runCatching { com.wareejiye.system.data.SubscriptionNotice.check(this) }   // also offline: expiry passes on the phone
                // No payment SMS for a while → wake-up call (Settings → SMS wake-up call). Never during a bundle send.
                // Busy = a USSD send is being dialled right now. Orders waiting for ZAAD's SMS ("Processing") no longer
                // block it: that is exactly when the 130 call helps the late SMS arrive, and an order stuck in
                // Processing used to stop the wake-up call forever.
                com.wareejiye.system.data.SmsWake.checkAndDial(this, com.wareejiye.system.ussd.UssdSession.lock.isLocked) {
                    db.smsDao().getAll().any { !it.processed && com.wareejiye.system.moduleA.isPaymentSender(it.phone) }   // payment came in → hang up
                }
            } catch (e: Exception) {
                Log.e(TAG, "Monitor loop error", e)
                if (e is kotlinx.coroutines.CancellationException) throw e
                com.wareejiye.system.data.DiagLog.once("looperr", "error", "Monitor loop error at '${com.wareejiye.system.data.LoopHealth.step}'" +
                    ": ${e.javaClass.simpleName}: ${e.message.orEmpty().take(200)}")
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
        private const val WATCHDOG_MS = 2 * 60_000L

        fun start(context: Context) {
            context.startForegroundService(Intent(context, HageMonitorService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, HageMonitorService::class.java))
        }
    }
}
