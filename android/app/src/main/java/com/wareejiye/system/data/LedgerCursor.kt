package com.wareejiye.system.data

import java.time.Instant

/**
 * Where each ledger sweep left off, so it reads only the SMS that arrived since the last sweep instead of
 * the whole inbox. The next sweep starts [OVERLAP] before the newest SMS already seen (a late or re-imported
 * SMS is still picked up; rows are stored once per Tix/ref), and never further back than [KEEP_DAYS].
 */
object LedgerCursor {
    private const val PREFS = "wareejiye_ledger_cursor"
    const val KEEP_DAYS = 3L
    private const val OVERLAP_SECONDS = 2 * 3600L

    private fun p() = com.wareejiye.system.HageApplication.instance
        .getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)

    /** Ledger rows and orders older than this are left alone (and trimmed). */
    fun keepSince(now: Instant = Instant.now()): Instant = now.minusSeconds(KEEP_DAYS * 24 * 3600)

    /** First SMS time the sweep [key] has to read. */
    fun scanFrom(key: String, now: Instant = Instant.now()): String {
        val floor = keepSince(now)
        val last = p().getString(key, null)?.let { runCatching { Instant.parse(it) }.getOrNull() }
        val from = last?.minusSeconds(OVERLAP_SECONDS)?.takeIf { it.isAfter(floor) } ?: floor
        return from.toString()
    }

    /** Remember the newest SMS time read, so the next sweep starts there. */
    fun save(key: String, newest: String?) {
        if (newest.isNullOrBlank()) return
        val prev = p().getString(key, null)
        if (prev == null || newest > prev) p().edit().putString(key, newest).apply()
    }
}
