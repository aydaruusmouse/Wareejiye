package com.wareejiye.backend

import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import io.ktor.server.application.*
import io.ktor.server.auth.jwt.*
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.sql.*
import org.jetbrains.exposed.sql.transactions.transaction
import org.mindrot.jbcrypt.BCrypt
import java.util.Date

/**
 * Sessions: a login lasts at most 12 hours and ends after 30 minutes without use.
 * Each request slides the 30 minutes (the cookie is re-issued), but never past start + 12 h.
 * A password change, reset or switch-off ends that person's other sessions ("signed out everywhere").
 */
object Sessions {
    const val IDLE_MS = 30 * 60_000L
    const val MAX_MS = 12 * 3600_000L
    private const val SLIDE_AFTER_MS = 60_000L

    fun token(alg: Algorithm, issuer: String, subject: String, claims: Map<String, String>, start: Long = System.currentTimeMillis()): String {
        val now = System.currentTimeMillis()
        val b = JWT.create().withIssuer(issuer).withSubject(subject).withIssuedAt(Date(now)).withClaim("st", start)
        claims.forEach { (k, v) -> b.withClaim(k, v) }
        return b.withExpiresAt(Date(minOf(now + IDLE_MS, start + MAX_MS))).sign(alg)
    }

    private fun key(scope: String, user: String) = "sess_after:$scope:${user.lowercase()}".take(64)

    /** Ends every session of this user that started before now. */
    fun revoke(scope: String, user: String) = transaction {
        Settings.upsert { it[Settings.key] = key(scope, user); it[value] = System.currentTimeMillis().toString() }
    }

    /** False when the session started before the last revoke, or is older than 12 h. */
    fun valid(scope: String, p: JWTPrincipal): Boolean {
        val st = p.payload.getClaim("st").asLong() ?: return false
        if (System.currentTimeMillis() - st > MAX_MS) return false
        val after = transaction { Settings.selectAll().where { Settings.key eq key(scope, p.subject ?: "") }.firstOrNull()?.get(Settings.value) }?.toLongOrNull() ?: 0L
        return st >= after
    }

    /** New token with a fresh idle window, or null when the current one is still young. */
    fun slide(alg: Algorithm, p: JWTPrincipal, claimNames: List<String>): String? {
        val iat = p.payload.issuedAt?.time ?: 0L
        if (System.currentTimeMillis() - iat < SLIDE_AFTER_MS) return null
        val st = p.payload.getClaim("st").asLong() ?: return null
        return token(alg, p.payload.issuer, p.subject ?: return null, claimNames.associateWith { p.payload.getClaim(it).asString().orEmpty() }, st)
    }

    fun cookieAge(p: JWTPrincipal): Int {
        val st = p.payload.getClaim("st").asLong() ?: return 0
        return (minOf(IDLE_MS, st + MAX_MS - System.currentTimeMillis()) / 1000).toInt().coerceAtLeast(0)
    }
}

/** Security alerts: kept in the activity log (action "alert.*") and shown on the owner's bell. */
object Alerts {
    @Serializable data class AlertRow(val at: String, val actor: String, val kind: String, val detail: String, val businessId: String?)

    fun raise(actor: String, kind: String, detail: String, businessId: String? = null) = Portal.audit(actor, "alert.$kind", businessId, detail)

    /** Raises an alert the first time a user signs in from an address. */
    fun checkIp(scope: String, user: String, ip: String, businessId: String? = null) = transaction {
        val k = "ips:$scope:${user.lowercase()}".take(64)
        val known = Settings.selectAll().where { Settings.key eq k }.firstOrNull()?.get(Settings.value).orEmpty().split(',').filter { it.isNotBlank() }
        if (ip in known) return@transaction
        if (known.isNotEmpty()) raise(if (scope == "admin") user else "biz:$user", "new_ip", "$scope sign-in from a new address $ip", businessId)
        Settings.upsert { it[Settings.key] = k; it[value] = (known + ip).takeLast(20).joinToString(",") }
    }

    fun list(limit: Int = 50): List<AlertRow> = transaction {
        AuditLog.selectAll().where { AuditLog.action like "alert.%" }.orderBy(AuditLog.at, SortOrder.DESC).limit(limit)
            .map { AlertRow(it[AuditLog.at], it[AuditLog.actor], it[AuditLog.action].removePrefix("alert."), it[AuditLog.detail], it[AuditLog.businessId]) }
    }
}

/** Risky admin actions need the person's password again (sent in the X-Confirm-Password header). */
object StepUp {
    fun verify(call: ApplicationCall, actor: String) {
        val pw = call.request.headers["X-Confirm-Password"].orEmpty()
        val hash = transaction { Admins.selectAll().where { Admins.username eq actor }.firstOrNull()?.get(Admins.passwordHash) }
        if (pw.isBlank() || hash == null || !BCrypt.checkpw(pw, hash)) throw StepUpNeeded()
    }
}
class StepUpNeeded : RuntimeException("Enter your password to confirm")

/** Headers that stop other sites framing the portal, sniffing types, or loading foreign scripts. */
fun Application.securityHeaders() {
    intercept(ApplicationCallPipeline.Plugins) {
        val h = call.response.headers
        h.append("X-Frame-Options", "DENY")
        h.append("X-Content-Type-Options", "nosniff")
        h.append("Referrer-Policy", "same-origin")
        h.append("Permissions-Policy", "camera=(), microphone=(), geolocation=()")
        h.append("Content-Security-Policy",
            "default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline' https://fonts.googleapis.com; " +
            "font-src 'self' https://fonts.gstatic.com data:; img-src 'self' data: blob:; connect-src 'self'; frame-ancestors 'none'; base-uri 'self'; form-action 'self'")
        if (NetRules.isHttps(call)) h.append("Strict-Transport-Security", "max-age=31536000; includeSubDomains")
    }
}
