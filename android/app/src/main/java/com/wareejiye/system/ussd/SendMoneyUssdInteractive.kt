package com.wareejiye.system.ussd

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Send-money USSD after balance check. When Accessibility PIN mode is on, runs opener via
 * [UssdExecutor.launchSystemUssdPopup] and injects PIN like [BalanceUssdInteractive] — Telephony-only
 * PIN often returns "invalid PIN format" on ZAAD.
 */
object SendMoneyUssdInteractive {

    private const val TAG = "SarifAuto"

    /** USSD dialers sometimes receive fullwidth * or bidi marks — breaks startsWith("*") checks. */
    private fun normalizeUssd(s: String): String {
        return s.trim()
            .trimStart {
                it == '\u200E' || it == '\u200F' || it == '\u202A' || it == '\u202B' ||
                    it == '\u2066' || it == '\u2067' || it == '\u2068' || it == '\u2069'
            }
            .replace('\uFF0A', '*')
            .replace('\u2217', '*')
    }

    /** `*220*…#` stacked transfer or `*800#` menu transfer — popup opener + AX service PIN. */
    private fun isAxPopupFirstSendStep(s: String): Boolean {
        return PlaceholderUssd.isAxPopupPinSendOpener(normalizeUssd(s))
    }

    private fun isPinDigits(s: String): Boolean {
        val t = s.trim()
        return t.isNotEmpty() && t.all { it.isDigit() } && t.length in 4..12
    }

    /**
     * Steps Telephony cannot send mid-session (menu keys, amounts) — must use Accessibility
     * when continuing a *800# / *220*…# session.
     */
    fun isBareInSessionSendStep(step: String): Boolean = shouldInjectSendFollowUpViaAccessibility(step)

    /**
     * After *800# / *220*…# + AX PIN, Telephony [TelephonyManager.sendUssdRequest] cannot send
     * in-session menu keys ("5", "2") on many devices — use Accessibility instead.
     */
    /**
     * Same balance summary + "OK" after a menu digit means we never left the old USSD session
     * (common when the balance overlay was still open).
     */
    private fun looksLikeStaleZaadBalanceOkScreen(text: String): Boolean {
        val t = text.lowercase()
        if (t.length > 900) return false
        // Bank top-up / transfer receipts often repeat "hadhaaga…" plus an OK control — not stale menu.
        if (looksLikeSendMoneySuccessOrBankReceipt(t)) return false
        // Avoid "ok" inside words (book, token, account…); match a standalone OK / acknowledgment.
        if (!Regex("""(?iu)(?<!\p{L})ok(?!\p{L})""").containsMatchIn(text)) return false
        if (!t.contains("hadhaag") && !t.contains("xisaab")) return false
        if (t.contains("dooro") && t.contains("adeega")) return false
        if (t.contains("fadlan") && t.contains("lacag")) return false
        if (t.contains("geli") || t.contains("gali")) return false
        if (t.contains("maclum") || t.contains("macluum")) return false
        return true
    }

    /** Lines that look like money movement / deposit success, not a stuck ZAAD balance-only overlay. */
    private fun looksLikeSendMoneySuccessOrBankReceipt(t: String): Boolean {
        if (t.contains("bank account") || t.contains("account-kaaga") || t.contains("account kaaga")) return true
        if (t.contains("ku shub") || t.contains("shubtey") || t.contains("shubay") || t.contains("shubtay")) return true
        if (t.contains("waxaad") && (t.contains("dirtay") || t.contains("sariftay") || t.contains("haysatay"))) return true
        if (t.contains("ayaad u dirtay") || t.contains("ka heshay")) return true
        if (t.contains("waxaad slsh")) return true
        if (t.contains("tixraac") && (t.contains("sariftay") || t.contains("waxaad"))) return true
        // e.g. "Waxaad $1 ku shubtey bank account…"
        if (Regex("""(?i)waxaad\s*\$""").containsMatchIn(t) && (t.contains("shub") || t.contains("bank"))) return true
        return false
    }

    private fun looksLikeInsufficientBalanceForSend(t: String): Boolean {
        val b = t.lowercase()
        return b.contains("kuguma filna") ||
            b.contains("kuma filna") ||
            b.contains("insufficient") ||
            (b.contains("hadhaaga") && b.contains("waa") && b.contains("filna"))
    }

    /** After “Ma hubtaa … Haa”, the next template line is often redundant (PIN already entered). */
    private fun isPostConfirmHaaStep(step: String, results: List<UssdResult>): Boolean {
        if (step.trim() != "1") return false
        return results.filterIsInstance<UssdResult.Message>().any {
            it.text.contains("hubtaa", ignoreCase = true)
        }
    }

    private fun shouldInjectSendFollowUpViaAccessibility(step: String): Boolean {
        val t = step.trim()
        if (t.isEmpty()) return false
        val c0 = t[0]
        if (c0 == '*' || c0 == '#') return false
        if (t.all { it.isDigit() }) return true
        return t.matches(Regex("""^\d+\.\d{1,6}$"""))
    }

    private suspend fun sendStepThroughAccessibility(
        appCtx: Context,
        step: String,
        staleMenuRetry: Int = 0
    ): UssdResult {
        val ut = UssdPinBridge.ussdTimings
        val t = step.trim()
        UssdPinBridge.abortSession()
        UssdAccessibilityService.prepareArmedInjectSession()
        val prefs = SecurePrefs(appCtx)
        val bankDigits = prefs.transferBankPinPlain.filter { it.isDigit() }
        val stepDigits = t.filter { it.isDigit() }
        // 3+ digits: service/bank secrets; also treat full {BANK_PIN} match (1–2 digits) as PIN so we
        // never arm a menu session on "Fadlan Geli … sirta ee Bangiga" (AX would skip-inject or stall).
        val isPinStep = (t.length in 3..12 && t.all { it.isDigit() }) ||
            (bankDigits.isNotEmpty() && stepDigits == bankDigits)
        val deferred = if (isPinStep) {
            UssdPinBridge.beginPinSession(t)
        } else {
            UssdPinBridge.beginMenuSession(t)
        }
        UssdAccessibilityService.scheduleArmedInjectKicks()
        val pinDelayMs = when {
            !isPinStep -> ut.sendArmDelayNonPinMs
            UssdPinBridge.isFastTransferCapture() && t.length >= 6 -> ut.sendArmDelayPinFastLongMs
            UssdPinBridge.isFastTransferCapture() -> ut.sendArmDelayPinFastShortMs
            else -> ut.sendArmDelayPinSlowMs
        }
        delay(pinDelayMs)
        val captured = withTimeoutOrNull(ut.sendAxFollowTimeoutMs) { deferred.await() }
        if (captured.isNullOrBlank()) {
            UssdPinBridge.abortSession()
            Log.w(TAG, "sendMoney: AX follow-up timeout stepLen=${t.length}")
            return UssdResult.Failure(-6, "accessibility follow-up timeout")
        }
        val singleMenuDigit = t.length == 1 && t[0].isDigit()
        if (singleMenuDigit && staleMenuRetry < 1 && looksLikeStaleZaadBalanceOkScreen(captured)) {
            Log.w(TAG, "sendMoney: menu digit produced stale balance screen — BACK + retry once")
            UssdPinBridge.abortSession()
            UssdAccessibilityService.dismissUssdBeforeNewSession()
            delay(ut.sendStaleMenuRetryMs)
            return sendStepThroughAccessibility(appCtx, step, staleMenuRetry + 1)
        }
        if (BalanceParser.isHardFailure(captured)) {
            UssdPinBridge.abortSession()
            UssdAccessibilityService.dismissUssdBeforeNewSession()
        }
        return UssdResult.Message(captured)
    }

    /**
     * Opens [code] in the phone's USSD popup (dialer), waits for the carrier prompt, then answers
     * [reply] (e.g. "1" = I agree) through the accessibility service and returns the carrier's replies.
     * Used for one-line reseller codes such as *134*{RECHARGE}*12*{PIN}# that ask for confirmation.
     */
    suspend fun dialThenReply(
        context: Context,
        executor: UssdExecutor,
        code: String,
        reply: String,
        promptWaitMs: Long = 20_000
    ): List<UssdResult> = withContext(Dispatchers.Main) {
        val appCtx = context.applicationContext
        if (!UssdAccessibilityService.isEnabled(appCtx)) {
            return@withContext listOf(UssdResult.Failure(UssdResult.FAILURE_USSD_LAUNCH, "Accessibility service is off — cannot answer the confirmation"))
        }
        UssdPinBridge.abortSession()
        if (!executor.launchSystemUssdPopup(normalizeUssd(code))) {
            return@withContext listOf(UssdResult.Failure(UssdResult.FAILURE_USSD_LAUNCH, "failed to launch USSD popup"))
        }
        Log.i(TAG, "dialThenReply: popup opened, waiting for prompt to answer '****'")
        val (prompt, finalReply) = UssdAccessibilityService.answerUssdPopup(reply, promptTimeoutMs = promptWaitMs)
        if (prompt == null) {
            val running = UssdAccessibilityService.isRunning()
            Log.w(TAG, "dialThenReply: prompt not answered (accessibility running=$running, waited up to ${promptWaitMs}ms)")
            // The carrier showed a message instead of the confirmation (e.g. low balance): report its text.
            if (finalReply.isNotBlank()) return@withContext listOf(UssdResult.Failure(-6, finalReply.trim()))
            return@withContext listOf(UssdResult.Failure(-6,
                if (running) "confirmation prompt not answered" else "Accessibility service not running — toggle ${com.wareejiye.system.Brand.name} off/on in Accessibility settings"))
        }
        Log.i(TAG, "dialThenReply: prompt='${prompt.take(120).replace(reply, "****")}' final='${finalReply.take(160).replace(reply, "****")}'")
        // Success/failure is judged on the final screen; fall back to the prompt if none was read.
        listOf(UssdResult.Message(finalReply.ifBlank { prompt }))
    }

    /**
     * Dials [code], then types each of [replies] into the screen that follows (any number of steps:
     * e.g. PIN only, or 1 → amount → PIN). Returns the last screen's text for success/failure checks.
     */
    suspend fun dialThenReplies(
        context: Context,
        executor: UssdExecutor,
        code: String,
        replies: List<String>,
        promptWaitMs: Long = 20_000
    ): List<UssdResult> = withContext(Dispatchers.Main) {
        if (replies.isEmpty()) {
            val appCtx = context.applicationContext
            UssdPinBridge.abortSession()
            if (!executor.launchSystemUssdPopup(normalizeUssd(code)))
                return@withContext listOf(UssdResult.Failure(UssdResult.FAILURE_USSD_LAUNCH, "failed to launch USSD popup"))
            if (!UssdAccessibilityService.isEnabled(appCtx)) return@withContext emptyList()
            return@withContext listOf(UssdResult.Message(UssdAccessibilityService.readUssdPopup(promptWaitMs)))
        }
        if (replies.size == 1) return@withContext dialThenReply(context, executor, code, replies[0], promptWaitMs)
        if (!UssdAccessibilityService.isEnabled(context.applicationContext)) {
            return@withContext listOf(UssdResult.Failure(UssdResult.FAILURE_USSD_LAUNCH, "Accessibility service is off — cannot answer the steps"))
        }
        UssdPinBridge.abortSession()
        if (!executor.launchSystemUssdPopup(normalizeUssd(code))) {
            return@withContext listOf(UssdResult.Failure(UssdResult.FAILURE_USSD_LAUNCH, "failed to launch USSD popup"))
        }
        var last = ""
        replies.forEachIndexed { i, r ->
            val final = i == replies.lastIndex
            val (prompt, reply) = UssdAccessibilityService.answerUssdPopup(r, promptTimeoutMs = promptWaitMs, dismissAfter = final)
            if (prompt == null) {
                Log.w(TAG, "dialThenReplies: step ${i + 2} not answered")
                return@withContext listOf(UssdResult.Failure(-6, reply.trim().ifBlank { "step ${i + 2} prompt not answered" }))
            }
            last = reply.ifBlank { prompt }
        }
        listOf(UssdResult.Message(last))
    }

    suspend fun runSendChain(
        context: Context,
        executor: UssdExecutor,
        steps: List<String>,
        stepDelayMs: Long,
        prefs: SecurePrefs,
        initialStepIndex: Int = 0,
        onEachStep: ((stepIndex: Int, result: UssdResult) -> Unit)? = null,
        /**
         * When balance was already *800# / *888# and send template starts with menu keys (no new
         * `*800#` line), Telephony must not be used for those keys — same USSD session continues.
         */
        assumeAccessibilityMenuFollowUps: Boolean = false
    ): List<UssdResult> = withContext(Dispatchers.Main) {
        val appCtx = context.applicationContext
        UssdPinBridge.applyRuntimeUssdTimings(prefs)
        val ut = UssdPinBridge.ussdTimings
        val trimmed = steps.map { it.trim() }.filter { it.isNotEmpty() }
        if (trimmed.isEmpty()) return@withContext emptyList()

        val axEnabled = UssdAccessibilityService.isEnabled(appCtx)
        val preferAx = prefs.useAccessibilityUssdPin && axEnabled
        val delayMs = stepDelayMs.coerceAtLeast(ut.sendStepDelayFloorMs)

        val results = mutableListOf<UssdResult>()
        fun appendAndNotify(r: UssdResult) {
            results.add(r)
            val n = initialStepIndex + results.size
            Log.d(TAG, "sendMoney: step $n -> ${r::class.simpleName}")
            onEachStep?.invoke(n, r)
        }

        // No accessibility service: only Telephony API (PIN-in-dialog won't work reliably).
        if (!axEnabled) {
            val chain = executor.sendChain(trimmed, betweenStepsMs = delayMs)
            chain.forEach { appendAndNotify(it) }
            return@withContext results
        }

        val fastTransfer = preferAx
        if (fastTransfer) UssdPinBridge.setFastTransferCapture(true)
        try {
            var i = 0
            /** True after *800# / *220*…# popup + successful AX PIN — remaining steps use AX, not Telephony. */
            var useAccessibilityFollowUps = assumeAccessibilityMenuFollowUps
            fun betweenStepPause(): Long = if (useAccessibilityFollowUps) {
                kotlin.math.max(ut.sendBetweenStepMenuMinMs, kotlin.math.min(delayMs, ut.sendBetweenStepMenuMaxMs))
            } else {
                delayMs
            }
            while (i < trimmed.size) {
                val openerRaw = trimmed[i]
                val opener = normalizeUssd(openerRaw)
                val nextPinDigits = if (i + 1 < trimmed.size && isPinDigits(trimmed[i + 1])) {
                    trimmed[i + 1]
                } else {
                    null
                }
                val axPopupOpener = isAxPopupFirstSendStep(opener)
                Log.d(
                    TAG,
                    "sendMoney: axEnabled=$axEnabled preferAx=$preferAx axPopupOpener=$axPopupOpener " +
                        "openerLen=${opener.length} openerPreview=${opener.take(28)}"
                )
                if (axPopupOpener) {
                    val pinDigits = nextPinDigits ?: PlaceholderUssd.resolvePinDigitsForUssd(prefs.pin)
                    Log.i(TAG, "sendMoney: popup opener → AX service PIN, then menu/stacked follow-up")
                    UssdPinBridge.abortSession()
                    val pinDeferred = UssdPinBridge.beginPinSession(pinDigits)
                    delay(if (fastTransfer) ut.sendOpenerPinDelayFastMs else ut.sendOpenerPinDelaySlowMs)
                    val launched = executor.launchSystemUssdPopup(opener)
                    if (!launched) {
                        UssdPinBridge.abortSession()
                        appendAndNotify(
                            UssdResult.Failure(
                                UssdResult.FAILURE_USSD_LAUNCH,
                                "failed to launch transfer USSD popup"
                            )
                        )
                        return@withContext results
                    }
                    val captured = withTimeoutOrNull(ut.sendPinAfterOpenTimeoutMs) { pinDeferred.await() }
                    if (captured.isNullOrBlank()) {
                        UssdPinBridge.abortSession()
                        Log.w(TAG, "sendMoney: AX PIN timeout after transfer opener")
                        appendAndNotify(
                            UssdResult.Failure(-7, "PIN timeout after transfer USSD opener")
                        )
                        return@withContext results
                    } else if (BalanceParser.isHardFailure(captured)) {
                        Log.w(TAG, "sendMoney: hard failure detected on opener, aborting transfer")
                        UssdAccessibilityService.dismissUssdBeforeNewSession()
                        appendAndNotify(UssdResult.Message(captured))
                        return@withContext results
                    } else {
                        useAccessibilityFollowUps = preferAx
                    }
                    appendAndNotify(UssdResult.Message(captured.orEmpty()))
                    i += if (nextPinDigits != null) 2 else 1
                    if (i < trimmed.size) delay(betweenStepPause())
                    continue
                }

                val followUp = useAccessibilityFollowUps && preferAx &&
                    shouldInjectSendFollowUpViaAccessibility(opener)
                Log.d(TAG, "sendMoney: step followUpAx=$followUp preview=${opener.take(24)}")
                val stepResult = if (followUp) {
                    sendStepThroughAccessibility(appCtx, opener)
                } else {
                    executor.sendOneStep(opener)
                }
                appendAndNotify(stepResult)
                val res = results.last()
                if (res is UssdResult.Failure && res.code == -6) {
                    val hadConfirmPrompt = results.filterIsInstance<UssdResult.Message>().any {
                        it.text.contains("hubtaa", ignoreCase = true)
                    }
                    if (hadConfirmPrompt && opener.trim() == "1") {
                        Log.i(
                            TAG,
                            "sendMoney: confirm (Haa) step timed out after network accepted — continuing as OK"
                        )
                        results[results.lastIndex] = UssdResult.Message("OK")
                    } else {
                        return@withContext results
                    }
                } else if (res is UssdResult.Failure) {
                    return@withContext results
                }
                if (res is UssdResult.Message) {
                    val body = res.text
                    if (looksLikeInsufficientBalanceForSend(body)) {
                        Log.w(TAG, "sendMoney: insufficient balance for requested amount — aborting transfer")
                        UssdAccessibilityService.dismissUssdBeforeNewSession()
                        return@withContext results
                    }
                    if (looksLikeSendMoneySuccessOrBankReceipt(body)) {
                        Log.i(TAG, "sendMoney: deposit success receipt — transfer complete")
                        return@withContext results
                    }
                    if (isPostConfirmHaaStep(opener, results)) {
                        Log.i(TAG, "sendMoney: Haa confirmed — skip trailing send template steps")
                        return@withContext results
                    }
                }
                if (res is UssdResult.Message && BalanceParser.isHardFailure(res.text)) {
                    Log.w(TAG, "sendMoney: hard failure detected in step, aborting transfer")
                    UssdAccessibilityService.dismissUssdBeforeNewSession()
                    return@withContext results
                }
                i += 1
                if (i < trimmed.size) delay(betweenStepPause())
            }
        } finally {
            if (fastTransfer) UssdPinBridge.setFastTransferCapture(false)
        }
        results
    }
}
