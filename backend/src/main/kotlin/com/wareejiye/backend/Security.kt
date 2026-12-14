package com.wareejiye.backend

import io.ktor.server.application.ApplicationCall
import io.ktor.server.plugins.origin
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.security.SecureRandom
import java.time.LocalDate
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.jetbrains.exposed.sql.transactions.transaction

/** Network rules: real client IP behind a proxy, and the optional admin IP allow-list. */
object NetRules {
    /** HAGE_TRUST_PROXY=1 when nginx (or another proxy) sits in front and sets X-Forwarded-For. */
    private val trustProxy = System.getenv("HAGE_TRUST_PROXY") == "1"

    /** HAGE_ADMIN_ALLOW=1.2.3.4,10.0.0.0/8 — only these may use the admin portal API. Empty = everyone. */
    private val allow: List<Pair<ByteArray, Int>> = System.getenv("HAGE_ADMIN_ALLOW").orEmpty()
        .split(',').map { it.trim() }.filter { it.isNotEmpty() }.mapNotNull { entry ->
            val ip = entry.substringBefore('/')
            val bytes = runCatching { java.net.InetAddress.getByName(ip).address }.getOrNull() ?: return@mapNotNull null
            bytes to (entry.substringAfter('/', "").toIntOrNull() ?: (bytes.size * 8))
        }

    fun clientIp(call: ApplicationCall): String {
        if (trustProxy) {
            // The proxy appends the real client as the last entry.
            call.request.headers["X-Forwarded-For"]?.split(',')?.lastOrNull()?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        }
        return call.request.local.remoteAddress
    }

    fun adminAllowed(call: ApplicationCall): Boolean {
        if (allow.isEmpty()) return true
        val ip = runCatching { java.net.InetAddress.getByName(clientIp(call)).address }.getOrNull() ?: return false
        return allow.any { (net, bits) -> net.size == ip.size && matches(net, ip, bits) }
    }

    private fun matches(net: ByteArray, ip: ByteArray, bits: Int): Boolean {
        var left = bits
        for (i in net.indices) {
            if (left <= 0) return true
            val mask = if (left >= 8) 0xFF else (0xFF shl (8 - left)) and 0xFF
            if ((net[i].toInt() and mask) != (ip[i].toInt() and mask)) return false
            left -= 8
        }
        return true
    }

    /** Cookie gets the Secure flag on HTTPS (direct, or via a proxy header) or when HAGE_SECURE_COOKIE=1. */
    fun isHttps(call: ApplicationCall): Boolean =
        System.getenv("HAGE_SECURE_COOKIE") == "1" ||
            call.request.origin.scheme == "https" ||
            (trustProxy && call.request.headers["X-Forwarded-Proto"].equals("https", ignoreCase = true))
}

/** Time-based one-time codes (RFC 6238; Google Authenticator, Microsoft Authenticator, Authy…). */
object Totp {
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"

    fun newSecret(): String {
        val bytes = ByteArray(20).also { SecureRandom().nextBytes(it) }
        val sb = StringBuilder()
        var buffer = 0; var bits = 0
        for (b in bytes) {
            buffer = (buffer shl 8) or (b.toInt() and 0xFF); bits += 8
            while (bits >= 5) { sb.append(ALPHABET[(buffer shr (bits - 5)) and 31]); bits -= 5 }
        }
        if (bits > 0) sb.append(ALPHABET[(buffer shl (5 - bits)) and 31])
        return sb.toString()
    }

    private fun decode(secret: String): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        var buffer = 0; var bits = 0
        for (c in secret.uppercase().filter { it in ALPHABET }) {
            buffer = (buffer shl 5) or ALPHABET.indexOf(c); bits += 5
            if (bits >= 8) { out.write((buffer shr (bits - 8)) and 0xFF); bits -= 8 }
        }
        return out.toByteArray()
    }

    private fun code(key: ByteArray, step: Long): String {
        val mac = Mac.getInstance("HmacSHA1").apply { init(SecretKeySpec(key, "HmacSHA1")) }
        val h = mac.doFinal(ByteBuffer.allocate(8).putLong(step).array())
        val o = h.last().toInt() and 0x0F
        val n = ((h[o].toInt() and 0x7F) shl 24) or ((h[o + 1].toInt() and 0xFF) shl 16) or
            ((h[o + 2].toInt() and 0xFF) shl 8) or (h[o + 3].toInt() and 0xFF)
        return (n % 1_000_000).toString().padStart(6, '0')
    }

    /** Accepts the current 30-second code and one step either side (clock drift). */
    fun verify(secret: String, input: String): Boolean {
        val typed = input.filter(Char::isDigit)
        if (typed.length != 6 || secret.isBlank()) return false
        val key = decode(secret)
        val step = System.currentTimeMillis() / 30_000L
        return (-1..1).any { java.security.MessageDigest.isEqual(code(key, step + it).toByteArray(), typed.toByteArray()) }
    }

    fun uri(user: String, secret: String) = "otpauth://totp/Wareejiye:$user?secret=$secret&issuer=Wareejiye"
}

/**
 * Data protection on the server: the data folder is readable only by the server's own user,
 * and the database is backed up every day as an AES-256 encrypted file (last 14 kept).
 */
object Backups {
    private val dataDir = File("data")
    private val dir = File(dataDir, "backups")
    private const val KEEP = 14

    fun lockDownDataDir() {
        runCatching {
            Files.setPosixFilePermissions(dataDir.toPath(), PosixFilePermissions.fromString("rwx------"))
            dataDir.walkTopDown().filter { it.isFile }.forEach {
                Files.setPosixFilePermissions(it.toPath(), PosixFilePermissions.fromString("rw-------"))
            }
        } // Windows has no POSIX permissions: nothing to do there.
    }

    fun schedule(cfg: Config) {
        if (!cfg.dbUrl.startsWith("jdbc:h2:")) return   // PostgreSQL: use pg_dump on the server instead.
        Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "hage-backup").apply { isDaemon = true } }
            .scheduleAtFixedRate({ runCatching { backup(cfg) }.onFailure { println("==> Backup failed: ${it.message}") } },
                1, 24 * 60, TimeUnit.MINUTES)
    }

    fun backup(cfg: Config) {
        dir.mkdirs()
        val tmp = File(dir, "tmp-${System.currentTimeMillis()}.zip")
        try {
            transaction { exec("BACKUP TO '${tmp.path.replace("\\", "/").replace("'", "")}'") }
            val out = File(dir, "hage-${LocalDate.now()}.zip.enc")
            out.writeBytes(encrypt(key(cfg), tmp.readBytes()))
            println("==> Encrypted backup written: ${out.path}")
        } finally { tmp.delete() }
        dir.listFiles { f -> f.name.endsWith(".zip.enc") }?.sortedByDescending { it.name }?.drop(KEEP)?.forEach { it.delete() }
        lockDownDataDir()
    }

    private fun key(cfg: Config): ByteArray = java.util.Base64.getUrlDecoder().decode(cfg.backupKey)

    /** File layout: 12-byte nonce, then AES-256-GCM ciphertext + tag. */
    fun encrypt(key: ByteArray, plain: ByteArray): ByteArray {
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv)) }
        return iv + c.doFinal(plain)
    }

    fun decrypt(key: ByteArray, data: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, data.copyOfRange(0, 12)))
        }
        return c.doFinal(data, 12, data.size - 12)
    }

    /** ./gradlew run --args="decrypt-backup data/backups/hage-2026-12-10.zip.enc restored.zip" */
    fun decryptFile(cfg: Config, input: String, output: String) {
        File(output).writeBytes(decrypt(key(cfg), File(input).readBytes()))
        println("Decrypted to $output — unzip it to get hage.mv.db")
    }
}
