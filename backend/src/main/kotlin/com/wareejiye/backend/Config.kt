package com.wareejiye.backend

import java.io.File
import java.security.SecureRandom
import java.util.Base64

/**
 * Settings come from environment variables; secrets that are not set are generated once and
 * kept in ./data so they survive restarts.
 *
 *  HAGE_PORT              default 8080
 *  HAGE_DB_URL            default jdbc:h2:file:./data/hage (local file). Postgres: jdbc:postgresql://host:5432/hage
 *  HAGE_DB_USER / HAGE_DB_PASSWORD
 *  HAGE_ADMIN_USER        portal owner login, default "khalid"
 *  HAGE_ADMIN_PASSWORD    owner password for the first start; generated + saved if not set
 *  HAGE_COLLECTOR_KEY     key your payment-collector phone uses; generated + saved if not set
 *  HAGE_JWT_SECRET        token signing secret; generated if not set
 */
data class Config(
    val port: Int,
    val dbUrl: String,
    val dbUser: String,
    val dbPassword: String,
    val ownerUser: String,
    val ownerPassword: String,
    val collectorKey: String,
    val jwtSecret: String,
    /** AES-256 key for the encrypted daily database backups (keep a copy somewhere safe, off the server). */
    val backupKey: String
) {
    companion object {
        private val dataDir = File("data").apply { mkdirs() }

        fun secret(bytes: Int = 24): String =
            Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(bytes).also { SecureRandom().nextBytes(it) })

        /** Env value, else a value stored in data/<file>, else a new random one saved there. */
        private fun persisted(env: String, file: String, make: () -> String = { secret() }, onCreate: (String) -> Unit = {}): String {
            System.getenv(env)?.takeIf { it.isNotBlank() }?.let { return it }
            val f = File(dataDir, file)
            if (f.exists()) return f.readText().trim()
            return make().also { f.writeText(it); onCreate(it) }
        }

        fun load(): Config = Config(
            port = System.getenv("HAGE_PORT")?.toIntOrNull() ?: 8080,
            dbUrl = System.getenv("HAGE_DB_URL") ?: "jdbc:h2:file:./data/hage;MODE=PostgreSQL",
            dbUser = System.getenv("HAGE_DB_USER") ?: "sa",
            dbPassword = System.getenv("HAGE_DB_PASSWORD") ?: "",
            ownerUser = System.getenv("HAGE_ADMIN_USER") ?: "khalid",
            ownerPassword = persisted("HAGE_ADMIN_PASSWORD", "admin.password") {
                println("==> Portal owner password created (saved in backend/data/admin.password)")
            },
            collectorKey = persisted("HAGE_COLLECTOR_KEY", "collector.key") {
                println("==> Payment-collector key created (saved in backend/data/collector.key)")
            },
            jwtSecret = persisted("HAGE_JWT_SECRET", "jwt.secret"),
            backupKey = persisted("HAGE_BACKUP_KEY", "backup.key", { secret(32) }) {
                println("==> Backup key created (saved in backend/data/backup.key) — copy it somewhere safe")
            }
        )
    }
}
