package com.wareejiye.system.data

/**
 * Per-send diagnostic cause. The USSD / accessibility layer records WHY a PIN step could not be
 * completed (PIN box not found, Send button not found, accessibility off, …); the exchange engine
 * reads it back after the dial and folds it into the phone log, so the portal shows the *cause* of
 * a stuck send, not just "no ZAAD confirmation".
 *
 * Never holds PINs or any secret — callers pass plain, human-readable status text only.
 * One reason at a time: reset() at the start of each send, note() overwrites (the most recent,
 * most specific cause wins), peek() reads it for the log.
 */
object SendDiag {
    @Volatile private var reason: String? = null

    fun reset() { reason = null }

    /** Record the cause of a send problem; a later call overrides an earlier one. */
    fun note(r: String) { reason = r.take(140) }

    /** The recorded cause, or null. Does not clear it. */
    fun peek(): String? = reason

    /** " — why: <cause>" for appending to a log line, or "" when nothing was recorded. */
    fun suffix(): String = reason?.let { " — why: $it" } ?: ""
}
