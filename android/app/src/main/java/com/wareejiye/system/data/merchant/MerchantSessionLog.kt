package com.wareejiye.system.data.merchant

import android.content.Context
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * A small, durable record of the merchant session's life — login, ready, expiry, failure — written
 * to the app's private files dir so it survives app restarts and the logcat ring buffer rotating.
 *
 * It exists to answer one question: how long does each Telesom session hold before it expires?
 * Each line is one event with a local timestamp; a READY..EXPIRED pair is one session's lifetime.
 *
 * It NEVER writes a password, PIN or OTP — only event names, the merchant name, and durations.
 *
 * Pull it (debug build) with:
 *   adb exec-out run-as com.wareejiye.system cat files/merchant_session.log
 */
object MerchantSessionLog {
    private const val FILE = "merchant_session.log"
    private const val MAX_LINES = 1000            // rolling cap; oldest trimmed
    private val STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.of("Africa/Mogadishu"))

    @Synchronized
    fun add(ctx: Context, event: String) {
        runCatching {
            val f = File(ctx.filesDir, FILE)
            f.appendText(STAMP.format(Instant.now()) + "  " + event + "\n")
            // Trim if it grew past the cap.
            val lines = f.readLines()
            if (lines.size > MAX_LINES) {
                f.writeText(lines.takeLast(MAX_LINES).joinToString("\n") + "\n")
            }
        }
    }

    /** Whole log, newest last; empty string if none yet. */
    fun dump(ctx: Context): String =
        runCatching { File(ctx.filesDir, FILE).readText() }.getOrDefault("")

    /** Human-readable duration, e.g. "3h 12m 40s". */
    fun held(fromMillis: Long, toMillis: Long): String {
        var s = ((toMillis - fromMillis) / 1000).coerceAtLeast(0)
        val h = s / 3600; s %= 3600
        val m = s / 60; s %= 60
        return buildString {
            if (h > 0) append("${h}h ")
            if (h > 0 || m > 0) append("${m}m ")
            append("${s}s")
        }.trim()
    }
}
