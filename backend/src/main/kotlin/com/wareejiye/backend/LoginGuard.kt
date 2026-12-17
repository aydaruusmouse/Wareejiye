package com.wareejiye.backend

import java.util.concurrent.ConcurrentHashMap

/**
 * Limits password guessing for 15 minutes: 5 failures lock that username; 20 failures lock that IP.
 * (The IP limit is higher because users behind the same proxy / NAT share one address.)
 */
object LoginGuard {
    private const val MAX_FAILS = 5
    private const val MAX_IP_FAILS = 20
    private const val WINDOW_MS = 15 * 60_000L
    private val fails = ConcurrentHashMap<String, MutableList<Long>>()

    private fun recent(key: String): MutableList<Long> {
        val now = System.currentTimeMillis()
        return fails.getOrPut(key) { mutableListOf() }.also { l -> synchronized(l) { l.removeAll { now - it > WINDOW_MS } } }
    }

    /** Throws if this user or IP is locked. */
    fun check(kind: String, user: String, ip: String) {
        val locked = listOf(recent("$kind:u:${user.trim().lowercase()}") to MAX_FAILS, recent("$kind:ip:$ip") to MAX_IP_FAILS)
            .filter { (l, max) -> l.size >= max }.map { it.first }
        if (locked.isNotEmpty()) {
            val oldest = locked.minOf { l -> synchronized(l) { l.minOrNull() ?: 0L } }
            val mins = ((oldest + WINDOW_MS - System.currentTimeMillis()) / 60_000L + 1).coerceAtLeast(1)
            throw PortalError("Too many wrong attempts. Try again in $mins minute(s)")
        }
    }

    fun failed(kind: String, user: String, ip: String) {
        val u = user.trim().lowercase()
        listOf("$kind:u:$u", "$kind:ip:$ip").forEach { k -> recent(k).let { l -> synchronized(l) { l.add(System.currentTimeMillis()) } } }
        Portal.audit(u.ifBlank { "?" }, "$kind.login_failed", null, "ip $ip")
        if (recent("$kind:u:$u").size == MAX_FAILS) Alerts.raise(u.ifBlank { "?" }, "locked", "$kind login locked for 15 minutes after $MAX_FAILS wrong passwords (ip $ip)")
        if (recent("$kind:ip:$ip").size == MAX_IP_FAILS) Alerts.raise("?", "locked", "$kind logins from ip $ip locked for 15 minutes")
    }

    fun succeeded(kind: String, user: String) { fails.remove("$kind:u:${user.trim().lowercase()}") }

    /** At least 8 characters with letters and numbers. */
    fun checkPassword(p: String, label: String = "Password") {
        if (p.length < 8 || p.none(Char::isLetter) || p.none(Char::isDigit))
            throw PortalError("$label must be at least 8 characters with letters and numbers")
    }
}
