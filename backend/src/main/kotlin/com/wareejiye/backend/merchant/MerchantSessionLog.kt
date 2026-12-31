package com.wareejiye.backend.merchant

import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * A durable, per-business record of the Telesom session's life on the server — login, ready, expiry,
 * renewal, failure — written to data/ so it survives a backend restart. It answers: how long each
 * session held, how long each renewal took, and how many times it expired.
 *
 * It never writes a password or OTP — only event names, the merchant name, and durations.
 * Read it with the admin endpoint GET /api/admin/businesses/{id}/merchant/log, or the file directly.
 */
object MerchantSessionLog {
    private const val MAX_LINES = 2000
    private val STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.of("Africa/Mogadishu"))
    private val dir = File("data").apply { runCatching { mkdirs() } }

    private fun file(businessId: String): File {
        val safe = businessId.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.ifBlank { "unknown" }
        return File(dir, "merchant-session-$safe.log")
    }

    @Synchronized
    fun add(businessId: String, event: String) {
        runCatching {
            val f = file(businessId)
            f.appendText(STAMP.format(Instant.now()) + "  " + event + "\n")
            val lines = f.readLines()
            if (lines.size > MAX_LINES) f.writeText(lines.takeLast(MAX_LINES).joinToString("\n") + "\n")
        }
    }

    fun dump(businessId: String): String = runCatching { file(businessId).readText() }.getOrDefault("")

    /** Human-readable duration, e.g. "3h 12m 40s". */
    fun held(fromMs: Long, toMs: Long): String {
        if (fromMs <= 0L) return "?"
        var s = ((toMs - fromMs) / 1000).coerceAtLeast(0)
        val h = s / 3600; s %= 3600
        val m = s / 60; s %= 60
        return buildString {
            if (h > 0) append("${h}h ")
            if (h > 0 || m > 0) append("${m}m ")
            append("${s}s")
        }.trim()
    }
}
