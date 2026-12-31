package com.wareejiye.system.ussd

import android.accessibilityservice.AccessibilityService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.content.Context
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
/**
 * Enters the PIN into the **system USSD dialog** when [UssdPinBridge] is armed.
 */
class UssdAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var injecting = false
    private var consecutiveFillNoClick = 0
    private var lastFailureElapsed = 0L
    @Volatile private var skipInjectDeliveryScheduled = false
    @Volatile private var armedInjectWasConfirmation = false
    private var lastInjectScreenBlob: String = ""

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        UssdPinBridge.applyRuntimeUssdTimings(SecurePrefs(this))
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        UssdPinBridge.abortReadUssdTextCapture()
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: android.view.accessibility.AccessibilityEvent?) {
        val pin = UssdPinBridge.armedPin
        val menuKey = UssdPinBridge.armedMenuKey
        val inputToInject = pin ?: menuKey
        if (inputToInject == null) {
            if (UssdPinBridge.hasReadCapturePending()) {
                tickReadCaptureSnapshot()
            }
            return
        }
        tryInjectArmedInput(pin, menuKey, inputToInject)
    }

    /**
     * Runs one inject attempt (same as [onAccessibilityEvent] when armed). Used on events and on
     * timed kicks so menu “1” is not blocked waiting for the next slow OEM accessibility event.
     */
    private fun tryInjectArmedInput(
        pin: String?,
        menuKey: String?,
        inputToInject: String
    ) {
        val ut = UssdPinBridge.ussdTimings
        if (injecting || skipInjectDeliveryScheduled) return
        if (UssdPinBridge.sessionAgeMs() > ut.axSessionMaxMs) {
            UssdPinBridge.abortSession()
            consecutiveFillNoClick = 0
            return
        }

        val now = SystemClock.elapsedRealtime()
        val debounceMs = if (menuKey != null) ut.axInjectDebounceMenuMs else ut.axInjectDebouncePinMs
        if (consecutiveFillNoClick > 0 && now - lastFailureElapsed < debounceMs) return

        val roots = collectCandidateRoots()
        for (root in roots) {
            try {
                val pkg = root.packageName?.toString().orEmpty()
                val blob = dumpNodeTexts(root)
                if (!isLikelyUssdWindow(pkg, blob)) continue
                if (pin != null && !looksLikeArmedPinEntryScreen(blob)) continue
                val prefAmount = UssdPinBridge.sendChainPreferredAmountDigits
                val bankPinDigits = UssdPinBridge.sendChainBankPinDigits
                val substitutingBankPinOnBankSirta = menuKey != null &&
                    looksLikeBankSecretNumberPrompt(blob) &&
                    !bankPinDigits.isNullOrBlank() &&
                    menuKey != bankPinDigits &&
                    (menuKey == prefAmount || isArmedMenuKeySendAmount(menuKey, prefAmount))
                armedInjectWasConfirmation =
                    menuKey != null && looksLikeTransferConfirmationPrompt(blob)
                lastInjectScreenBlob = blob
                val fillText = when {
                    pin != null -> pin
                    menuKey != null -> {
                        val pref = prefAmount
                        when {
                            substitutingBankPinOnBankSirta -> {
                                Log.d(
                                    TAG,
                                    "USSD AX: bank secret prompt — injecting bank PIN (armed menuKey=$menuKey)"
                                )
                                bankPinDigits!!
                            }
                            looksLikeAmountEntryPrompt(blob) && !pref.isNullOrBlank() -> {
                                if (pref != menuKey) {
                                    Log.d(TAG, "USSD AX: lacagta screen — inject $pref not template $menuKey")
                                }
                                pref
                            }
                            else -> menuKey
                        }
                    }
                    else -> inputToInject
                }
                if (menuKey != null && !looksLikeUssdMenuPrompt(blob) && !looksLikeAmountEntryPrompt(blob) &&
                    !looksLikeMiscInfoEntryPrompt(blob)
                ) {
                    if (looksLikeBankSecretNumberPrompt(blob) &&
                        isArmedMenuKeySendAmount(menuKey, prefAmount) &&
                        bankPinDigits.isNullOrBlank()
                    ) {
                        Log.w(
                            TAG,
                            "USSD AX: bank sirta + armed amount $menuKey but bank PIN not configured — skip inject"
                        )
                        scheduleSkipInjectDelivery(blob, ut, fast = UssdPinBridge.isFastTransferCapture())
                        return
                    }
                    // Bank sirta + armed menu "1" but no bank PIN: advance (template duplicate before {BANK_PIN}).
                    if (looksLikeBankSecretNumberPrompt(blob) &&
                        menuKey.isNotEmpty() &&
                        menuKey.all { it.isDigit() } &&
                        menuKey == "1"
                    ) {
                        Log.w(
                            TAG,
                            "USSD AX: bank sirta screen but armed menuKey=$menuKey — skip inject, advance to next step"
                        )
                        scheduleSkipInjectDelivery(blob, ut, fast = UssdPinBridge.isFastTransferCapture())
                        return
                    }
                    if (!looksLikeBankSecretNumberPrompt(blob)) {
                        continue
                    }
                }

                injecting = true
                val wasMenuOnly = menuKey != null
                val preferPlainMenuField = wasMenuOnly && !substitutingBankPinOnBankSirta
                val filled = fillInput(root, fillText, preferPlainFieldForMenu = preferPlainMenuField)
                val clicked = if (filled) clickConfirm(root) else false
                if (!filled || !clicked) {
                    Log.w(TAG, "USSD AX: pkg=$pkg fill=$filled click=$clicked (fail streak=$consecutiveFillNoClick)")
                    // Record the cause for the phone log (no PIN/secret text — just what the screen was missing).
                    com.wareejiye.system.data.SendDiag.note(
                        if (!filled) "the app couldn't find the PIN box on this phone's USSD screen"
                        else "the PIN was entered but the Send/OK button wasn't found on this phone"
                    )
                    consecutiveFillNoClick++
                    lastFailureElapsed = SystemClock.elapsedRealtime()
                    injecting = false
                    if (consecutiveFillNoClick >= ut.axMaxFailStreak) {
                        Log.e(TAG, "USSD AX: abort after ${ut.axMaxFailStreak} failed inject attempts")
                        consecutiveFillNoClick = 0
                        UssdPinBridge.finishWithCapturedText(null)
                    }
                    continue
                }

                consecutiveFillNoClick = 0
                UssdPinBridge.clearArmedInput()
                // Release before capture delays: PIN session can complete and [BalanceUssdInteractive]
                // arms menu "1" immediately; kicks must not hit `if (injecting) return` during 420ms+ waits.
                injecting = false
                val fastXfer = UssdPinBridge.isFastTransferCapture()
                val delay1 = when {
                    armedInjectWasConfirmation && fastXfer -> ut.axFastXferMenuCaptureFirstMs
                    fastXfer && wasMenuOnly -> ut.axFastXferMenuCaptureFirstMs
                    wasMenuOnly -> ut.axCaptureDelayMenuMs
                    fastXfer -> ut.axFastXferAfterPinFirstMs
                    else -> ut.axCaptureDelayAfterPinMs
                }
                val delay2 = when {
                    fastXfer && wasMenuOnly -> ut.axFastXferMenuCaptureSecondMs
                    wasMenuOnly -> ut.axCaptureSecondMenuMs
                    fastXfer -> ut.axFastXferAfterPinSecondMs
                    else -> ut.axCaptureSecondPassMs
                }
                val thirdMenuMs = if (fastXfer && wasMenuOnly) ut.axFastXferThirdMenuMs else ut.axCaptureThirdMenuMs
                mainHandler.postDelayed({
                    val first = capturePhoneOrActiveWindowText()
                    val maxCaptureAttempts = if (fastXfer && wasMenuOnly) {
                        ut.axMenuMaxCaptureAttemptsFast
                    } else {
                        ut.axMenuMaxCaptureAttemptsSlow
                    }
                    fun deliverOrRetryCapture(merged: String, attempt: Int) {
                        val confirmOk = armedInjectWasConfirmation &&
                            (merged.isNotBlank() || attempt >= 1)
                        if (isPlausibleUssdCapture(merged) || confirmOk || attempt >= maxCaptureAttempts) {
                            val out = when {
                                merged.isNotBlank() -> merged
                                armedInjectWasConfirmation -> lastInjectScreenBlob.ifBlank { "OK" }
                                else -> ""
                            }
                            if (!isPlausibleUssdCapture(merged) && !confirmOk) {
                                Log.w(TAG, "USSD AX: weak capture after retries attempt=$attempt len=${merged.length}")
                            } else if (confirmOk && merged.isBlank()) {
                                Log.d(TAG, "USSD AX: confirm step — dialog closed after Haa, continuing send chain")
                            }
                            Log.d(TAG, "USSD AX: captured len=${out.length} preview=${out.take(200)}")
                            armedInjectWasConfirmation = false
                            UssdPinBridge.finishWithCapturedText(out.ifBlank { null })
                            return
                        }
                        val wait = if (fastXfer && wasMenuOnly) {
                            (ut.axImplausibleRetryBaseMs + ut.axImplausibleRetryStepMs * attempt)
                                .coerceAtMost(ut.axImplausibleFastCapMs)
                        } else {
                            (ut.axImplausibleSlowBaseMs + ut.axImplausibleSlowStepMs * attempt)
                                .coerceAtMost(ut.axImplausibleSlowCapMs)
                        }
                        Log.w(TAG, "USSD AX: implausible capture (launcher/widget?) retry in ${wait}ms")
                        mainHandler.postDelayed({
                            val snap = capturePhoneOrActiveWindowText()
                            deliverOrRetryCapture(selectBetterUssdCapture(merged, snap), attempt + 1)
                        }, wait)
                    }
                    // After PIN, ZAAD often shows “Dooro Adeega” menu quickly — avoid full 900+650ms wait.
                    val fastMenu = !wasMenuOnly && looksLikePostPinServiceMenu(first)
                    if (fastMenu) {
                        Log.d(TAG, "USSD AX: fast capture after PIN (service menu)")
                        mainHandler.postDelayed({
                            val second = capturePhoneOrActiveWindowText()
                            val merged = selectBetterUssdCapture(first, second)
                            deliverOrRetryCapture(merged, 0)
                        }, ut.axCaptureFastPinMenuSecondMs)
                    } else {
                        mainHandler.postDelayed({
                            val second = capturePhoneOrActiveWindowText()
                            var merged = selectBetterUssdCapture(first, second)
                            if (wasMenuOnly) {
                                // Samsung: balance line can appear after IME/focus settles — one more read.
                                mainHandler.postDelayed({
                                    val third = capturePhoneOrActiveWindowText()
                                    merged = selectBetterUssdCapture(merged, third)
                                    deliverOrRetryCapture(merged, 0)
                                }, thirdMenuMs)
                            } else {
                                deliverOrRetryCapture(merged, 0)
                            }
                        }, delay2)
                    }
                }, delay1)
                return
            } finally {
                root.recycle()
            }
        }
    }

    private fun resetInjectDebouncingForNewSession() {
        consecutiveFillNoClick = 0
        lastFailureElapsed = 0L
        skipInjectDeliveryScheduled = false
        armedInjectWasConfirmation = false
        lastInjectScreenBlob = ""
    }

    /** One skip-inject completion per armed step — avoids 8+ AX events scheduling duplicate work (main-thread jank). */
    private fun scheduleSkipInjectDelivery(blob: String, ut: UssdRuntimeTimings, fast: Boolean) {
        if (skipInjectDeliveryScheduled) return
        skipInjectDeliveryScheduled = true
        consecutiveFillNoClick = 0
        val delayMs = if (fast) ut.axSkipInjectDeliverFastMs else ut.axSkipInjectDeliverSlowMs
        mainHandler.postDelayed({
            skipInjectDeliveryScheduled = false
            val merged = capturePhoneOrActiveWindowText().ifBlank { blob }
            Log.d(TAG, "USSD AX: skip-inject capture len=${merged.length} preview=${merged.take(160)}")
            UssdPinBridge.finishWithCapturedText(merged.ifBlank { null })
        }, delayMs)
    }

    /** True when the focused window is our UI — global BACK would call Activity.onBackPressed and exit. */
    private fun isOurAppFocusedWindow(): Boolean {
        val active = rootInActiveWindow ?: return false
        try {
            return active.packageName?.toString().equals(packageName, ignoreCase = true)
        } finally {
            active.recycle()
        }
    }

    /** True when a system phone/telecom window still shows USSD dialog content (stale session). */
    private fun hasLingeringPhoneUssdWindow(): Boolean {
        for (root in collectCandidateRoots()) {
            try {
                val pkg = root.packageName?.toString().orEmpty()
                if (phoneWindowSortScore(pkg) <= 0) continue
                val blob = dumpNodeTexts(root).lowercase()
                if (blob.isBlank()) continue
                if (looksLikeLingeringUssdDialog(blob)) return true
            } finally {
                root.recycle()
            }
        }
        return false
    }

    private fun looksLikeLingeringUssdDialog(blob: String): Boolean {
        if (blob.length < 8) return false
        return blob.contains("hadhaag") ||
            blob.contains("dooro adeega") ||
            blob.contains("itus hadhaaga") ||
            blob.contains("geli pin") ||
            blob.contains("fadlan geli") ||
            blob.contains("connection problem") ||
            blob.contains("invalid mmi") ||
            blob.contains("session busy") ||
            blob.contains("network error") ||
            blob.contains("zaad") ||
            Regex("""(?i)slsh\s*[\d,]+""").containsMatchIn(blob)
    }

    /** Tap OK/Send on the phone USSD layer without requiring our app to lose focus. */
    private fun tryDismissPhoneUssdOverlay(): Boolean {
        var dismissed = false
        for (root in collectCandidateRoots()) {
            try {
                if (phoneWindowSortScore(root.packageName?.toString().orEmpty()) > 0) {
                    dismissed = clickConfirm(root) || dismissed
                }
            } finally {
                root.recycle()
            }
        }
        return dismissed
    }

    private fun tickReadCaptureSnapshot() {
        if (!UssdPinBridge.hasReadCapturePending()) return
        val blob = capturePhoneOrActiveWindowText()
        if (blob.isNotBlank()) {
            UssdPinBridge.offerReadCaptureCandidate(blob)
            Log.d(TAG, "USSD AX: read-capture tick len=${blob.length} preview=${blob.take(120)}")
        }
    }

    private fun finalizeReadCaptureSnapshot() {
        if (!UssdPinBridge.hasReadCapturePending()) return
        tickReadCaptureSnapshot()
        UssdPinBridge.finalizeReadUssdTextCaptureFromAccessibility()
    }

    private fun collectCandidateRoots(): List<AccessibilityNodeInfo> {
        val list = ArrayList<AccessibilityNodeInfo>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            val wins = windows
            if (wins != null && wins.isNotEmpty()) {
                val scored = ArrayList<Pair<Int, AccessibilityNodeInfo>>()
                for (w in wins) {
                    val r = w.root ?: continue
                    val pkg = r.packageName?.toString().orEmpty()
                    scored.add(phoneWindowSortScore(pkg) to r)
                }
                scored.sortByDescending { it.first }
                for ((_, r) in scored) list.add(r)
            }
        }
        if (list.isEmpty()) {
            rootInActiveWindow?.let { list.add(it) }
        }
        return list
    }

    /** Prefer system phone / telecom layers so we do not pick [packageName] first. */
    private fun phoneWindowSortScore(pkg: String): Int {
        val p = pkg.lowercase()
        return when {
            p.contains("android.phone") -> 100
            p.contains("server.telecom") -> 95
            p.contains("incallui") -> 90
            p.contains("smart.caller") -> 85
            p.contains("dialer") -> 80
            p.contains("transsion") && (p.contains("call") || p.contains("phone")) -> 75
            p.contains("mediatek") && p.contains("telephony") -> 70
            else -> 0
        }
    }

    /**
     * USSD runs in the phone stack. Never treat our own UI as USSD: the disclaimer contains
     * the word "USSD", which previously matched and drove "Start monitor" clicks.
     */
    private fun isLikelyUssdWindow(pkg: String, blob: String): Boolean {
        if (pkg.equals(packageName, ignoreCase = true)) return false
        val p = pkg.lowercase()
        if (p.contains("android.phone")) return true
        if (p.contains("server.telecom")) return true
        if (p.contains("incallui")) return true
        if (p.contains("dialer")) return true
        if (p.contains("smart.caller")) return true
        if (p.contains("transsion") && (p.contains("call") || p.contains("phone"))) return true
        if (p.contains("mediatek") && p.contains("telephony")) return true
        if (p.contains("samsung") && (p.contains("phone") || p.contains("call") || p.contains("telecom") ||
                p.contains("telephonyui") || p.contains("incallui"))) return true
        // Odd OEM pkg: only if text is clearly carrier USSD (not generic "USSD" help copy)
        return blobLooksLikeCarrierPinScreen(blob) ||
            blobLooksLikeCarrierUssdSnapshot(blob) ||
            looksLikeAmountEntryPrompt(blob) ||
            looksLikeMiscInfoEntryPrompt(blob) ||
            blobLooksLikeLenientUssdOverlay(blob)
    }

    /** USSD copy often uses “gali” (not “geli”), e.g. “Fadlan gali pinka” (bank PIN). */
    private fun blobHasSomaliEnterVerb(b: String): Boolean =
        b.contains("geli") || b.contains("gali")

    private fun blobLooksLikeCarrierPinScreen(blob: String): Boolean {
        val b = blob.lowercase()
        if (b.contains("zaad") || b.contains("[-zaad")) return true
        if (looksLikeBankSecretNumberPrompt(blob)) return true
        if (blobHasSomaliEnterVerb(b) && (b.contains("pin") || b.contains("pink"))) return true
        if (b.contains("fadlan") && (b.contains("pin") || b.contains("pink"))) return true
        if (b.contains("enter your pin")) return true
        return false
    }

    /** True when dump is Samsung launcher, Bixby widget strip, or dial-pad chrome — not USSD. */
    private fun looksLikeNonUssdPhoneChrome(blob: String): Boolean {
        val b = blob.lowercase()
        // Launcher pager without carrier text (USSD never uses this copy).
        if (b.contains("page 1 of 2") && !hasCarrierUssdAnchor(blob)) return true
        if (b.contains("page 1 of 2") && (b.contains("widget") || b.contains("weather") || b.contains("camera"))) {
            return true
        }
        if (b.contains("current weather") && b.contains("forecast")) return true
        if (b.contains("today widget") || b.contains("today, thursday") || b.contains("today, friday")) return true
        if (b.contains("partly cloudy") || b.contains("rain likely tomorrow")) return true
        if (b.contains("more options") && b.contains("voicemail") && b.contains("search")) return true
        if (b.contains("asterisk") && b.contains("wxyz") && b.contains("voicemail")) return true
        return false
    }

    /**
     * Sarif / ZAAD flash receipt in the USSD stack (e.g. “Tixraac… Waxaad … u sariftay SLSH…”).
     * Not an interactive step — must not score above “Fadlan Geli lacagta” or the amount is skipped.
     */
    private fun looksLikeFlashTransferReceipt(blob: String): Boolean {
        val b = blob.lowercase()
        if (b.contains("ayaad u dirtay") || b.contains("ka heshay")) return true
        if (b.contains("waxaad slsh")) return true
        if (b.contains("waxaad") && b.contains("sariftay")) return true
        if (b.contains("tixraac") && (b.contains("sariftay") || b.contains("waxaad"))) return true
        // Bank-to-account deposit / top-up receipt in USSD (same scoring as flash receipt).
        if (b.contains("ku shub") || b.contains("shubtey") || b.contains("shubay") || b.contains("shubtay")) return true
        if (b.contains("bank account") || b.contains("account-kaaga") || b.contains("account kaaga")) return true
        if (Regex("""(?i)waxaad\s*\$""").containsMatchIn(b) && (b.contains("shub") || b.contains("bank"))) return true
        return false
    }

    /** Somali/Telesom USSD almost always mentions service or money; launcher dumps do not. */
    private fun hasCarrierUssdAnchor(blob: String): Boolean {
        if (looksLikeFlashTransferReceipt(blob)) return true
        val b = blob.lowercase()
        return b.contains("zaad") || b.contains("sarifka") || b.contains("adeeg") ||
            b.contains("hadhaag") || b.contains("xisaab") || b.contains("dooro") ||
            b.contains("itus hadhaaga") || b.contains("lacag") || b.contains("geli") ||
            b.contains("gali") || b.contains("fadlan") || b.contains("dara-salaam") ||
            b.contains("maclum") || b.contains("macluum") || b.contains("bank") ||
            b.contains("hubtaa") ||
            Regex("""\$[\d,.]+""").containsMatchIn(blob) ||
            Regex("""(?i)slsh\s*[\d,]+""").containsMatchIn(blob)
    }

    /** Prefer dialogs that look like live USSD over stale balance-only dumps when several phone windows exist. */
    private fun ussdBlobPriorityScore(blob: String): Int {
        if (blob.isBlank()) return 0
        if (blobContainsAppDisclaimerJunk(blob)) return 0
        if (looksLikeNonUssdPhoneChrome(blob)) return 0
        // Success receipt must be capturable (focus often returns to our app here). Keep below
        // interactive prompts (95) so "Fadlan Geli lacagta" still wins when both appear in dumps.
        if (looksLikeFlashTransferReceipt(blob)) return 84
        if (looksLikeTransferConfirmationPrompt(blob)) return 88
        if (blobLooksLikeCarrierPinScreen(blob)) return 92
        if (looksLikeAmountEntryPrompt(blob) || looksLikeMiscInfoEntryPrompt(blob) ||
            looksLikeBankSecretNumberPrompt(blob)
        ) {
            return 95
        }
        if (blobLooksLikeCarrierUssdSnapshot(blob)) return 100
        if (blobLooksLikeLenientUssdOverlay(blob) && hasCarrierUssdAnchor(blob)) return 80
        if (blobLooksLikeLenientUssdOverlay(blob)) return 25
        return 5
    }

    private fun selectBetterUssdCapture(a: String, b: String): String {
        val sa = ussdBlobPriorityScore(a)
        val sb = ussdBlobPriorityScore(b)
        if (sb > sa) return b
        if (sa > sb) return a
        val aErr = BalanceParser.looksLikeStackedPhoneUssdModemError(a)
        val bErr = BalanceParser.looksLikeStackedPhoneUssdModemError(b)
        return when {
            aErr && !bErr -> b
            !aErr && bErr -> a
            a.length != b.length -> if (a.length < b.length) a else b
            else -> a
        }
    }

    /** True if this is real carrier USSD text, not the home screen / widgets. */
    private fun isPlausibleUssdCapture(blob: String): Boolean {
        if (blob.isBlank()) return false
        return ussdBlobPriorityScore(blob) >= 70
    }

    /** When two windows score the same, prefer a clean snapshot over RIL error stacks and shorter over longer. */
    private fun preferSameScoreUssdBlobOver(candidate: String, currentBest: String): Boolean {
        val cErr = BalanceParser.looksLikeStackedPhoneUssdModemError(candidate)
        val bErr = BalanceParser.looksLikeStackedPhoneUssdModemError(currentBest)
        return when {
            cErr && !bErr -> false
            !cErr && bErr -> true
            candidate.length < currentBest.length -> true
            else -> false
        }
    }

    private fun captureBestScoredUssdFromWindows(wins: List<AccessibilityWindowInfo>): Pair<String, Int> {
        var best = ""
        var bestSc = -1
        for (w in wins) {
            val r = w.root ?: continue
            try {
                val pkg = r.packageName?.toString().orEmpty()
                if (pkg.equals(packageName, ignoreCase = true)) continue
                val blob = dumpNodeTexts(r).trim()
                if (blob.isEmpty()) continue
                val sc = ussdBlobPriorityScore(blob)
                if (sc <= 0) continue
                val replace = when {
                    sc > bestSc -> true
                    sc < bestSc -> false
                    best.isEmpty() -> true
                    else -> preferSameScoreUssdBlobOver(blob, best)
                }
                if (replace) {
                    bestSc = sc
                    best = blob
                }
            } finally {
                r.recycle()
            }
        }
        return best to bestSc
    }

    private fun capturePhoneOrActiveWindowText(): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            val wins = windows
            if (wins != null) {
                val (bestAll, scAll) = captureBestScoredUssdFromWindows(wins)
                if (scAll >= 70 && bestAll.isNotEmpty()) {
                    Log.d(
                        TAG,
                        "USSD AX: capture best-window sc=$scAll len=${bestAll.length} preview=${bestAll.take(120)}"
                    )
                    return bestAll
                }
                var bestPhoneBlob = ""
                var bestPhoneScore = -1
                for (w in wins) {
                    val r = w.root ?: continue
                    try {
                        val pkg = r.packageName?.toString().orEmpty()
                        if (isPhoneStackPackage(pkg) || pkg.lowercase().contains("systemui")) {
                            val blob = dumpNodeTexts(r).trim()
                            if (blob.isEmpty()) continue
                            val score = ussdBlobPriorityScore(blob)
                            if (score > bestPhoneScore || (score == bestPhoneScore && blob.length > bestPhoneBlob.length)) {
                                bestPhoneScore = score
                                bestPhoneBlob = blob
                            }
                        }
                    } finally {
                        r.recycle()
                    }
                }
                val minPhoneSc = if (UssdPinBridge.isFastTransferCapture()) 70 else 80
                if (bestPhoneBlob.isNotEmpty() && bestPhoneScore >= minPhoneSc) return bestPhoneBlob
                // Samsung / OEM: USSD can stay open while focus returns to our app — window may not
                // match [isPhoneStackPackage] but still holds the balance/menu text.
                for (w in wins) {
                    val r = w.root ?: continue
                    try {
                        val pkg = r.packageName?.toString().orEmpty()
                        if (pkg.equals(packageName, ignoreCase = true)) continue
                        val blob = dumpNodeTexts(r)
                        if (blobLooksLikeCarrierUssdSnapshot(blob)) {
                            Log.d(TAG, "USSD AX: capture from non-active window pkg=${pkg.take(48)} len=${blob.length}")
                            return blob
                        }
                    } finally {
                        r.recycle()
                    }
                }
                // Balance-only screens often lack "Dooro Adeega" / menu lines — still USSD overlay.
                var lenientBest = ""
                for (w in wins) {
                    val r = w.root ?: continue
                    try {
                        val pkg = r.packageName?.toString().orEmpty()
                        if (pkg.equals(packageName, ignoreCase = true)) continue
                        val blob = dumpNodeTexts(r).trim()
                        if (!blobLooksLikeLenientUssdOverlay(blob) || !hasCarrierUssdAnchor(blob)) continue
                        if (blob.length > lenientBest.length) lenientBest = blob
                    } finally {
                        r.recycle()
                    }
                }
                if (lenientBest.isNotEmpty()) {
                    Log.d(TAG, "USSD AX: capture lenient overlay len=${lenientBest.length} preview=${lenientBest.take(120)}")
                    return lenientBest
                }
            }
        }
        val active = rootInActiveWindow ?: return ""
        try {
            val pkg = active.packageName?.toString().orEmpty()
            if (pkg.equals(packageName, ignoreCase = true)) {
                // USSD can remain behind our UI; scan windows again for the richest carrier snapshot.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    val wins = windows
                    if (wins != null) {
                        var best = ""
                        var bestSc = -1
                        for (w in wins) {
                            val r = w.root ?: continue
                            try {
                                val p = r.packageName?.toString().orEmpty()
                                if (p.equals(packageName, ignoreCase = true)) continue
                                val blob = dumpNodeTexts(r).trim()
                                if (blob.isEmpty()) continue
                                val sc = ussdBlobPriorityScore(blob)
                                if (sc > bestSc || (sc == bestSc && blob.length > best.length)) {
                                    bestSc = sc
                                    best = blob
                                }
                            } finally {
                                r.recycle()
                            }
                        }
                        val minBg = if (UssdPinBridge.isFastTransferCapture()) 70 else 80
                        if (best.isNotEmpty() && bestSc >= minBg && hasCarrierUssdAnchor(best)) {
                            Log.d(TAG, "USSD AX: capture from background while app focused len=${best.length}")
                            return best
                        }
                    }
                }
                Log.w(TAG, "USSD AX: skip capture — active window is our app (focus left USSD dialog)")
                return ""
            }
            val blob = dumpNodeTexts(active)
            if (blobContainsAppDisclaimerJunk(blob)) return ""
            if (looksLikeNonUssdPhoneChrome(blob) || ussdBlobPriorityScore(blob) < 70) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    val wins = windows
                    if (wins != null) {
                        val (b2, s2) = captureBestScoredUssdFromWindows(wins)
                        if (s2 >= 70 && b2.isNotEmpty()) return b2
                    }
                }
                return ""
            }
            return blob
        } finally {
            active.recycle()
        }
    }

    /** True when dumped text is clearly the carrier USSD dialog, not random system chrome. */
    private fun blobLooksLikeCarrierUssdSnapshot(blob: String): Boolean {
        if (blob.length < 12) return false
        if (blobContainsAppDisclaimerJunk(blob)) return false
        if (looksLikeNonUssdPhoneChrome(blob)) return false
        val b = blob.lowercase()

        if (looksLikeFlashTransferReceipt(blob)) return false

        if (b.contains("dooro") && b.contains("adeega")) return true
        if (b.contains("itus hadhaaga")) return true
        if (b.contains("hadhaageedu") || b.contains("hadhaagaagu")) return true
        if (b.contains("hadhaaga") && Regex("""\d""").containsMatchIn(blob)) return true
        if (b.contains("slsh") || b.contains("[-zaad")) return true
        if (b.contains("lacag dirid") || b.contains("lacag labixid")) return true
        if (looksLikeAmountEntryPrompt(blob)) return true
        if (looksLikeMiscInfoEntryPrompt(blob)) return true
        if (looksLikeBankSecretNumberPrompt(blob)) return true
        if (blobHasSomaliEnterVerb(blob) && (b.contains("pin") || b.contains("pink"))) return true
        if (b.contains("fadlan") && (b.contains("pin") || b.contains("pink"))) return true
        if (b.contains("zaad") && b.contains("pin")) return true
        return false
    }

    /**
     * Broader match when the balance screen uses short Somali/English lines without the main menu header.
     */
    private fun blobLooksLikeLenientUssdOverlay(blob: String): Boolean {
        if (blob.length < 24) return false
        if (blobContainsAppDisclaimerJunk(blob)) return false
        if (looksLikeNonUssdPhoneChrome(blob)) return false
        val b = blob.lowercase()
        
        if (b.contains("ayaad u dirtay") || b.contains("ka heshay") || b.contains("waxaad slsh")) {
            return false
        }
        
        if (b.contains("start monitor") || b.contains("stacked code per step")) return false
        if (b.contains("ussd behavior depends")) return false
        if (Regex("""(?i)slsh\s*[\d,]+|slsh\s*\d""").containsMatchIn(blob)) return true
        if (Regex("""(?i)hadhaag|haraaga|hareeraha|irirsinka|jeeg""").containsMatchIn(blob)) return true
        if (Regex("""(?i)\b(waa|waa\s+)\s*slsh""").containsMatchIn(blob)) return true
        // Numbered menu + Send/Cancel exists on dialer too — require a carrier/menu anchor.
        if (Regex("""(?m)^\s*\d+[\).\-\:]\s+\p{L}""").containsMatchIn(blob) && b.contains("send") && b.contains("cancel")) {
            return hasCarrierUssdAnchor(blob)
        }
        if (b.contains("send") && b.contains("cancel") && blob.length >= 48 &&
            Regex("""\d{2,}""").containsMatchIn(blob)
        ) {
            return hasCarrierUssdAnchor(blob)
        }
        return false
    }

    private fun blobContainsAppDisclaimerJunk(blob: String): Boolean {
        val b = blob.lowercase()
        return b.contains("ussd behavior depends") && b.contains("stacked code per step")
    }

    private fun isPhoneStackPackage(pkg: String): Boolean {
        val p = pkg.lowercase()
        if (p.equals(packageName, ignoreCase = true)) return false
        return p.contains("android.phone") ||
            p.contains("server.telecom") ||
            p.contains("incallui") ||
            p.contains("smart.caller") ||
            (p.contains("dialer") && !p.equals(packageName, ignoreCase = true)) ||
            (p.contains("transsion") && (p.contains("call") || p.contains("phone"))) ||
            p.contains("telephonyui") ||
            (p.contains("samsung") && (p.contains("phone") || p.contains("call") || p.contains("telecom"))) ||
            (p.contains("sec.android") && (p.contains("phone") || p.contains("call") || p.contains("telephony"))) ||
            p.contains("mediatek") && p.contains("telephony")
    }

    override fun onInterrupt() {
        UssdPinBridge.abortSession()
        UssdPinBridge.abortReadUssdTextCapture()
        injecting = false
        consecutiveFillNoClick = 0
    }

    private fun fillInput(
        root: AccessibilityNodeInfo,
        input: String,
        preferPlainFieldForMenu: Boolean
    ): Boolean {
        // After PIN, focus can remain on the password box while the service menu is visible — send
        // menu digits to a visible non-password EditText first when present.
        val amountOrShortMenuPlain = preferPlainFieldForMenu && (
            (input.all { it.isDigit() } && input.length in 1..12) ||
                input.matches(Regex("""^\d+(\.\d{1,8})?$"""))
            )
        if (amountOrShortMenuPlain) {
            findPlainUssdEditText(root)?.use { target ->
                if (setText(target, input)) {
                    Log.d(TAG, "USSD AX: SET_TEXT on plain USSD EditText (menu/amount)")
                    return true
                }
            }
        }
        root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.let { focus ->
            try {
                val cn = focus.className?.toString().orEmpty()
                if (focus.isEditable && (cn.contains("EditText") || focus.isPassword)) {
                    if (setText(focus, input)) {
                        Log.d(TAG, "USSD AX: SET_TEXT on focused EditText/password")
                        return true
                    }
                }
            } finally {
                focus.recycle()
            }
        }
        findPinEditText(root)?.use { target ->
            if (setText(target, input)) {
                Log.d(TAG, "USSD AX: SET_TEXT on USSD EditText (class=${target.className})")
                return true
            }
        }
        return false
    }

    /** USSD response / menu input line — not the PIN/password field. */
    private fun findPlainUssdEditText(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val cn = node.className?.toString().orEmpty()
        if (node.isEditable && cn.contains("EditText", ignoreCase = true) && !node.isPassword) {
            return AccessibilityNodeInfo.obtain(node)
        }
        for (i in 0 until node.childCount) {
            val c = node.getChild(i) ?: continue
            try {
                findPlainUssdEditText(c)?.let { return it }
            } finally {
                c.recycle()
            }
        }
        return null
    }

    private inline fun <T> AccessibilityNodeInfo.use(block: (AccessibilityNodeInfo) -> T): T {
        try {
            return block(this)
        } finally {
            recycle()
        }
    }

    private fun setText(node: AccessibilityNodeInfo, pin: String): Boolean {
        val args = Bundle()
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, pin)
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    /**
     * Only real [EditText] or password fields — avoid Transsion TextView that reports [isEditable]
     * for floating toolbars / selection handles.
     */
    private fun findPinEditText(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val cn = node.className?.toString().orEmpty()
        val isPinField = node.isEditable &&
            (cn.contains("EditText", ignoreCase = true) || node.isPassword)
        if (isPinField) {
            return AccessibilityNodeInfo.obtain(node)
        }
        for (i in 0 until node.childCount) {
            val c = node.getChild(i) ?: continue
            try {
                findPinEditText(c)?.let { return it }
            } finally {
                c.recycle()
            }
        }
        return null
    }

    private fun clickConfirm(root: AccessibilityNodeInfo): Boolean {
        val labels = listOf(
            "ok", "send", "submit", "confirm", "done", "apply",
            "xaqiij", "dir", "go", "haah", "hagaag", "hagaaq", "diiwaan", "xaqiiji"
        )
        if (tryClickLabels(root, labels)) return true
        if (tryClickByViewId(root)) return true
        if (clickAnyButtonClass(root)) return true
        return false
    }

    private fun tryClickByViewId(node: AccessibilityNodeInfo): Boolean {
        val id = node.viewIdResourceName?.lowercase().orEmpty()
        if (node.isClickable && (
                id.contains("button1") || id.contains("positive") ||
                    id.contains("ok") || id.contains("confirm") || id.contains("send")
                )
        ) {
            if (node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                Log.d(TAG, "USSD AX: clicked id=$id")
                return true
            }
        }
        for (i in 0 until node.childCount) {
            val c = node.getChild(i) ?: continue
            try {
                if (tryClickByViewId(c)) return true
            } finally {
                c.recycle()
            }
        }
        return false
    }

    private fun clickAnyButtonClass(node: AccessibilityNodeInfo): Boolean {
        val cn = node.className?.toString().orEmpty()
        if (node.isClickable && cn.contains("Button", ignoreCase = true)) {
            val t = node.text?.toString().orEmpty()
            val tLower = t.trim().lowercase()
            val denied = DENIED_BUTTON_TEXTS.any { denied ->
                tLower == denied || (denied.length > 3 && tLower.contains(denied))
            }
            if (!denied && t.length <= 24) {
                if (node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    Log.d(TAG, "USSD AX: clicked Button text=$t class=$cn")
                    return true
                }
            }
        }
        for (i in 0 until node.childCount) {
            val c = node.getChild(i) ?: continue
            try {
                if (clickAnyButtonClass(c)) return true
            } finally {
                c.recycle()
            }
        }
        return false
    }

    private fun tryClickLabels(node: AccessibilityNodeInfo, labels: List<String>): Boolean {
        val text = node.text?.toString()?.lowercase()?.trim().orEmpty()
        val desc = node.contentDescription?.toString()?.lowercase()?.trim().orEmpty()
        if (node.isClickable) {
            if (labels.any { text == it || (it.length > 2 && text.contains(it)) }) {
                if (node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    Log.d(TAG, "USSD AX: clicked label text=$text")
                    return true
                }
            }
            if (labels.any { desc.contains(it) }) {
                if (node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    Log.d(TAG, "USSD AX: clicked desc=$desc")
                    return true
                }
            }
        }
        for (i in 0 until node.childCount) {
            val c = node.getChild(i) ?: continue
            try {
                if (tryClickLabels(c, labels)) return true
            } finally {
                c.recycle()
            }
        }
        return false
    }

    private fun dumpNodeTexts(node: AccessibilityNodeInfo): String {
        val sb = StringBuilder()
        appendTexts(node, sb, 0)
        return sb.toString()
    }

    private fun appendTexts(node: AccessibilityNodeInfo, sb: StringBuilder, depth: Int) {
        if (depth > 45) return
        node.text?.let { if (it.isNotEmpty()) sb.append(it).append('\n') }
        node.contentDescription?.let { if (it.isNotEmpty()) sb.append(it).append('\n') }
        for (i in 0 until node.childCount) {
            val c = node.getChild(i) ?: continue
            try {
                appendTexts(c, sb, depth + 1)
            } finally {
                c.recycle()
            }
        }
    }

    /** True when the armed menu step is the send-money amount (e.g. `0.3`), not a menu index. */
    private fun isArmedMenuKeySendAmount(menuKey: String, preferredAmount: String?): Boolean {
        val m = menuKey.trim()
        if (m.contains('.') && m.matches(Regex("""^\d+\.\d{1,6}$"""))) return true
        val pref = preferredAmount?.trim()
        if (pref.isNullOrEmpty()) return false
        // Require a decimal on at least one side so `1` (menu) is not treated as amount `1`.
        if (!m.contains('.') && !pref.contains('.')) return false
        return m == pref
    }

    /**
     * Dara-Salaam / bank USSD: “Fadlan Geli Numberkaaga sirta ee Bangiga” (no English “pin” word).
     */
    private fun looksLikeBankSecretNumberPrompt(blob: String): Boolean {
        val b = blob.lowercase()
        if (b.contains("numberkaaga") && b.contains("sirt")) return true
        if (b.contains("bangiga") && b.contains("sirt")) return true
        if (b.contains("bangi") && b.contains("sirt") && b.contains("number")) return true
        // “Numberkaaga … Bangiga” without “sirt” in some carrier builds.
        if (b.contains("numberkaaga") && (b.contains("bangiga") || b.contains("bangi"))) return true
        if (blobHasSomaliEnterVerb(b) && b.contains("account") && (b.contains("bang") || b.contains("bank"))) {
            return true
        }
        // Shorter carrier copy: “geli/gali … bang” without explicit “sirt” (bank BIN still goes here).
        if (blobHasSomaliEnterVerb(b) && (b.contains("bang") || b.contains("bank"))) return true
        return false
    }

    /**
     * Screens where an armed digit string is typed into the USSD field: service PIN, bank secret,
     * or maclumadka / reference (`{BANK_PIN}` e.g. 333999) — those often lack the word “pin”.
     */
    private fun looksLikeArmedPinEntryScreen(blob: String): Boolean {
        if (looksLikeUssdPinPrompt(blob)) return true
        if (looksLikeMiscInfoEntryPrompt(blob)) return true
        return false
    }

    private fun looksLikeUssdPinPrompt(blob: String): Boolean {
        val b = blob.lowercase()
        if (b.contains("enter your pin")) return true
        if (looksLikeBankSecretNumberPrompt(blob)) return true
        if (b.contains("pinka") || b.contains("pinkada") || b.contains("pink-ka")) return true
        if (blobHasSomaliEnterVerb(b) && (b.contains("pin") || b.contains("pink"))) return true
        if (b.contains("fadlan") && (b.contains("pin") || b.contains("pink"))) return true
        if ((b.contains("zaad") || b.contains("[-zaad")) && b.contains("pin")) return true
        return (b.contains("pin") || b.contains("pink")) &&
            (b.contains("enter") || blobHasSomaliEnterVerb(b) || b.contains("fadlan") || b.contains("your pin"))
    }

    /** Right after PIN submit, carrier shows service list (same lines as menu picker). */
    private fun looksLikePostPinServiceMenu(blob: String): Boolean {
        val b = blob.lowercase()
        if (b.contains("dooro") && b.contains("adeega")) return true
        if (b.contains("itus hadhaaga") && Regex("""(?m)^\s*1[\).\-\:]""").containsMatchIn(blob)) return true
        return false
    }

    /** “Fadlan Geli lacagta” / enter amount — not a numbered menu but still needs menu-key inject path. */
    private fun looksLikeAmountEntryPrompt(blob: String): Boolean {
        val b = blob.lowercase()
        if (b.contains("pink") || b.contains("pin")) return false
        if (blobHasSomaliEnterVerb(b) && b.contains("lacag")) return true
        if (b.contains("fadlan") && b.contains("lacag")) return true
        return false
    }

    /**
     * “Fadlan gali maclumadka” / macluumaad (enter reference or extra info) — often **1** then bank PIN.
     */
    private fun looksLikeMiscInfoEntryPrompt(blob: String): Boolean {
        val b = blob.lowercase()
        if (b.contains("maclum") || b.contains("macluum")) return true
        if (blobHasSomaliEnterVerb(b) && b.contains("xog")) return true
        return false
    }

    /** “Ma hubtaa … 1. Haa / 2. Maya” — final transfer confirm; dialog often closes right after Send. */
    private fun looksLikeTransferConfirmationPrompt(blob: String): Boolean {
        val b = blob.lowercase()
        if (!b.contains("hubtaa")) return false
        return b.contains("haa") || b.contains("maya") ||
            Regex("""(?m)^\s*1[\).\-\:]""").containsMatchIn(blob)
    }

    private fun looksLikeUssdMenuPrompt(blob: String): Boolean {
        val b = blob.lowercase()
        if (looksLikeTransferConfirmationPrompt(blob)) return true
        if (BalanceParser.looksLikeTelesom800RootMenuBeforeZaad(blob)) return false
        // ZAAD service / balance option screens — these must win even if the node dump still contains
        // “PIN” from the previous step; an early looksLikeUssdPinPrompt-only gate blocked menu “1”
        // and left users stuck on Dooro adeega / Itus hadhaaga.
        if (b.contains("dooro") && b.contains("adeega")) return true
        if (b.contains("itus hadhaaga")) return true
        if (b.contains("lacag dirid")) return true
        if (Regex("""(?m)^\s*1[\).\-\:]""").containsMatchIn(blob)) return true
        if (Regex("""(?m)^\s*2[\).\-\:]""").containsMatchIn(blob)) return true
        if (Regex("""(?i)\b(press|choose|select|dooro|riix)\s*\d+\b""").containsMatchIn(blob)) return true
        if (looksLikeUssdPinPrompt(blob)) return false
        return false
    }

    /**
     * Carrier-neutral popup answer: finds the USSD popup that has a text box (any carrier wording),
     * returns its text, types [reply] and presses Send. Null when no such popup is visible yet.
     */
    private fun answerVisibleUssdPrompt(reply: String): String? {
        for (root in collectCandidateRoots()) {
            val pkg = root.packageName?.toString().orEmpty()
            if (pkg == packageName) continue
            val edit = findPinEditText(root) ?: continue
            val prompt = dumpNodeTexts(root)
            val typed = setText(edit, reply)
            edit.recycle()
            if (!typed) continue
            val clicked = clickConfirm(root)
            Log.i(TAG, "answerPopup: typed '${if (reply.length > 1) "****" else reply}' clicked=$clicked pkg=$pkg prompt=${prompt.take(160)}")
            if (clicked) return prompt
        }
        return null
    }

    /** Taps OK/close on the carrier popup until it is gone (Samsung sometimes needs a second tap). */
    suspend fun dismissUntilGone(timeoutMs: Long = 4_000) {
        val t0 = android.os.SystemClock.elapsedRealtime()
        while (android.os.SystemClock.elapsedRealtime() - t0 < timeoutMs) {
            if (visibleUssdText().isBlank()) { Log.i(TAG, "answerPopup: popup closed"); return }
            if (!tryDismissPhoneUssdOverlay() && !isOurAppFocusedWindow()) performGlobalAction(GLOBAL_ACTION_BACK)
            kotlinx.coroutines.delay(400)
        }
        Log.w(TAG, "answerPopup: popup still visible after ${timeoutMs}ms")
    }

    fun forceDismissFromCompanion() {
        tryDismissPhoneUssdOverlay()
    }

    /** Text of the visible USSD popup (any phone-stack window), or "" when none. */
    private fun visibleUssdText(): String {
        for (root in collectCandidateRoots()) {
            val pkg = root.packageName?.toString().orEmpty()
            if (pkg == packageName) continue
            val t = dumpNodeTexts(root)
            if (t.isNotBlank() && isPhoneStackPackage(pkg)) return t
        }
        return ""
    }

    companion object {
        private const val TAG = "SarifAuto"

        /**
         * Waits for the carrier prompt, answers [reply], then waits for the next screen and returns
         * (prompt, finalReply). Null prompt = no popup with a text box appeared within [promptTimeoutMs].
         */
        /** Waits for a USSD popup and returns its text (then closes it); "" if none within [timeoutMs]. */
        suspend fun readUssdPopup(timeoutMs: Long = 20_000): String {
            val svc = instance ?: return ""
            val t0 = android.os.SystemClock.elapsedRealtime()
            kotlinx.coroutines.delay(1500)
            while (android.os.SystemClock.elapsedRealtime() - t0 < timeoutMs) {
                val t = svc.visibleUssdText()
                // Skip the "USSD code running…" progress dialog; wait for the carrier text.
                if (t.isNotBlank() && !t.contains("running", true) && !t.contains("socodsan", true)) {
                    svc.forceDismissFromCompanion()
                    return t
                }
                kotlinx.coroutines.delay(300)
            }
            return ""
        }

        suspend fun answerUssdPopup(
            reply: String,
            promptTimeoutMs: Long = 20_000,
            replyTimeoutMs: Long = 20_000,
            /** False for a middle step: leave the next screen open so the next answer can be typed. */
            dismissAfter: Boolean = true
        ): Pair<String?, String> {
            val start = android.os.SystemClock.elapsedRealtime()
            // The service can be "on" in Settings but not yet connected (e.g. right after an app update).
            var svcOrNull = instance
            while (svcOrNull == null && android.os.SystemClock.elapsedRealtime() - start < 5_000) {
                kotlinx.coroutines.delay(250); svcOrNull = instance
            }
            val svc = svcOrNull ?: run {
                Log.e(TAG, "answerPopup: accessibility service is enabled but NOT running — turn Wareejiye off and on in Settings > Accessibility > Installed apps")
                return null to ""
            }
            var prompt: String? = null
            var seen = ""   // last popup text seen (e.g. a carrier notice with no input box)
            while (prompt == null && android.os.SystemClock.elapsedRealtime() - start < promptTimeoutMs) {
                prompt = svc.answerVisibleUssdPrompt(reply)
                if (prompt == null) {
                    svc.visibleUssdText().takeIf { it.isNotBlank() }?.let { seen = it }
                    kotlinx.coroutines.delay(250)
                }
            }
            if (prompt == null) {
                if (seen.isNotBlank()) {
                    Log.i(TAG, "answerPopup: no input box — carrier said: ${seen.take(200)}")
                    svc.dismissUntilGone()
                }
                return null to seen
            }
            // Wait for the carrier's answer screen (text different from the prompt).
            var last = ""
            val t0 = android.os.SystemClock.elapsedRealtime()
            kotlinx.coroutines.delay(800)
            while (android.os.SystemClock.elapsedRealtime() - t0 < replyTimeoutMs) {
                val now = svc.visibleUssdText()
                if (now.isNotBlank() && now != prompt && !now.contains("…") ) { last = now; break }
                kotlinx.coroutines.delay(300)
            }
            Log.i(TAG, "answerPopup: reply=${last.take(200).let { if (reply.isNotEmpty()) it.replace(reply, "****") else it }} dismiss=$dismissAfter")
            if (dismissAfter) svc.dismissUntilGone()
            return prompt to last
        }

        @Volatile
        private var instance: UssdAccessibilityService? = null

        /** True when the service is actually connected (not just switched on in Settings). */
        fun isRunning(): Boolean = instance != null

        /** Clears inject debounce so PIN→menu transition is not delayed ~400ms+ waiting out streak. */
        fun prepareArmedInjectSession() {
            instance?.resetInjectDebouncingForNewSession()
        }

        fun forceDismissDialog() {
            val s = instance ?: return
            s.mainHandler.post {
                s.tryDismissPhoneUssdOverlay()
                if (s.isOurAppFocusedWindow()) {
                    Log.w(TAG, "forceDismiss: skip BACK — Suge is focused (would close the app)")
                    return@post
                }
                s.performGlobalAction(GLOBAL_ACTION_BACK)
            }
        }

        /**
         * Closes a lingering USSD overlay (e.g. balance "OK") before dialing a new `*800#` transfer.
         * Skips when our activity has focus — [GLOBAL_ACTION_BACK] would finish the foreground activity.
         */
        fun dismissUssdBeforeNewSession() {
            val s = instance ?: return
            s.mainHandler.post {
                val clicked = s.tryDismissPhoneUssdOverlay()
                if (s.isOurAppFocusedWindow()) {
                    if (clicked) {
                        Log.d(TAG, "dismissUssd: tapped OK on phone USSD while app focused")
                    } else {
                        Log.w(TAG, "dismissUssd: skip BACK — Suge is focused (would close the app)")
                    }
                    return@post
                }
                s.performGlobalAction(GLOBAL_ACTION_BACK)
            }
        }

        /**
         * After a failed or missed balance USSD, clear stale dialogs so the next cycle can dial again.
         * Tries OK on the phone layer first; uses BACK only when our app is not in the foreground.
         */
        suspend fun recoverStaleUssdSession(
            context: Context,
            backPresses: Int = 1,
            gapMs: Long = 150L,
        ) {
            if (!isEnabled(context)) return
            withContext(Dispatchers.Main.immediate) {
                val s = instance ?: return@withContext
                val clicked = s.tryDismissPhoneUssdOverlay()
                if (clicked) delay(gapMs)
                repeat(backPresses.coerceIn(1, 3)) { i ->
                    if (s.isOurAppFocusedWindow()) {
                        Log.d(TAG, "recoverStaleUssd: stop BACK — Suge focused (press ${i + 1}/$backPresses)")
                        return@repeat
                    }
                    s.performGlobalAction(GLOBAL_ACTION_BACK)
                    if (i < backPresses - 1) delay(gapMs)
                }
                if (s.isOurAppFocusedWindow() && s.hasLingeringPhoneUssdWindow()) {
                    Log.w(TAG, "recoverStaleUssd: USSD still visible while app focused — retry OK tap")
                    if (s.tryDismissPhoneUssdOverlay()) delay(gapMs)
                }
            }
        }

        /**
         * Proactive inject passes — Transsion/OEMs often deliver sparse events; kicks avoid 5–10s waits
         * before typing menu “1”.
         */
        fun scheduleArmedInjectKicks() {
            val s = instance ?: return
            val ut = UssdPinBridge.ussdTimings
            val runTry: () -> Unit = {
                val pin = UssdPinBridge.armedPin
                val menuKey = UssdPinBridge.armedMenuKey
                val input = pin ?: menuKey
                if (input != null) {
                    s.tryInjectArmedInput(pin, menuKey, input)
                }
            }
            s.mainHandler.post { runTry() }
            for (d in ut.axInjectKickDelaysMs) {
                s.mainHandler.postDelayed({ runTry() }, d)
            }
        }

        /**
         * Snapshot the phone USSD window a few times then finalize [UssdPinBridge.beginReadUssdTextCapture].
         * No-op if this service is not connected.
         */
        fun scheduleReadCaptureAssisted() {
            val s = instance ?: return
            val ut = UssdPinBridge.ussdTimings
            for (d in ut.axReadCaptureTickMs) {
                s.mainHandler.postDelayed({ s.tickReadCaptureSnapshot() }, d)
            }
            for (d in ut.axReadCaptureFinalizeMs) {
                s.mainHandler.postDelayed({ s.finalizeReadCaptureSnapshot() }, d)
            }
        }

        /** Labels on Suge main screen — never auto-click via accessibility. */
        private val DENIED_BUTTON_TEXTS = setOf(
            "start monitor",
            "stop",
            "open accessibility settings"
        )

        fun isEnabled(context: android.content.Context): Boolean {
            val cn = android.content.ComponentName(context, UssdAccessibilityService::class.java)
            val flat = cn.flattenToString()
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false
            val splitter = TextUtils.SimpleStringSplitter(':')
            splitter.setString(enabled)
            // Settings may hold the long form (pkg/pkg.ussd.X) or the short one (pkg/.ussd.X): compare as components.
            for (part in splitter) {
                if (part.equals(flat, ignoreCase = true)) return true
                if (android.content.ComponentName.unflattenFromString(part) == cn) return true
            }
            return false
        }
    }
}
