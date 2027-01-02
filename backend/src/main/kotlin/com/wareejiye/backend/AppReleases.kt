package com.wareejiye.backend

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.sql.ResultRow
import org.jetbrains.exposed.sql.Table
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.transaction
import org.jetbrains.exposed.sql.upsert
import java.io.File
import java.security.MessageDigest

/** The current published APK for each brand flavor (one row per flavor = the latest). */
object AppReleases : Table("app_releases") {
    val flavor = varchar("flavor", 16)                 // wareejiye | habeeye
    val versionCode = integer("version_code")
    val versionName = varchar("version_name", 32)
    val fileName = varchar("file_name", 160)
    val sha256 = varchar("sha256", 80)
    val sizeBytes = long("size_bytes").default(0)
    val notes = text("notes").default("")
    /** Mandatory = the app forces the update before it can be used; otherwise a dismissible prompt. */
    val mandatory = bool("mandatory").default(false)
    val uploadedAt = varchar("uploaded_at", 40).default("")
    val uploadedBy = varchar("uploaded_by", 64).default("")
    override val primaryKey = PrimaryKey(flavor)
}

@Serializable
data class AppReleaseDto(
    val flavor: String = "",
    @SerialName("version_code") val versionCode: Int = 0,
    @SerialName("version_name") val versionName: String = "",
    /** Relative to the app's server base, e.g. "downloads/wareejiye/Wareejiye-3.24.apk". */
    val url: String = "",
    val sha256: String = "",
    @SerialName("size_bytes") val sizeBytes: Long = 0,
    val notes: String = "",
    val mandatory: Boolean = false,
    @SerialName("uploaded_at") val uploadedAt: String = "",
    @SerialName("uploaded_by") val uploadedBy: String = "",
    /** False when no APK is published yet for this flavor (the portal shows an empty slot). */
    val available: Boolean = false
)

/** Hosts the signed APKs under data/downloads/<flavor>/ and records the latest per flavor. */
object AppDist {
    private val root = File("data/downloads").apply { mkdirs() }
    val downloadsDir: File get() = root
    private fun normFlavor(f: String) = if (f.trim().lowercase() == "habeeye") "habeeye" else "wareejiye"
    private fun label(fl: String) = if (fl == "habeeye") "Habeeye" else "Wareejiye"
    private fun dirFor(fl: String) = File(root, fl).apply { mkdirs() }

    /** Save the uploaded APK bytes and record it as the current release for [flavor]. */
    fun publish(flavor: String, versionCode: Int, versionName: String, bytes: ByteArray, notes: String, mandatory: Boolean, actor: String): AppReleaseDto {
        val fl = normFlavor(flavor)
        val safeName = "${label(fl)}-${versionName.ifBlank { versionCode.toString() }}.apk"
        val target = File(dirFor(fl), safeName)
        target.writeBytes(bytes)
        // Keep only the current APK for this flavor so the folder never fills with old builds.
        dirFor(fl).listFiles()?.filter { it.isFile && it.name != safeName }?.forEach { runCatching { it.delete() } }
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        transaction {
            AppReleases.upsert {
                it[AppReleases.flavor] = fl; it[AppReleases.versionCode] = versionCode
                it[AppReleases.versionName] = versionName.ifBlank { versionCode.toString() }
                it[fileName] = safeName; it[sha256] = sha; it[sizeBytes] = bytes.size.toLong()
                it[AppReleases.notes] = notes.trim(); it[AppReleases.mandatory] = mandatory
                it[uploadedAt] = java.time.Instant.now().toString(); it[uploadedBy] = actor
            }
        }
        return latest(fl)!!
    }

    fun latest(flavor: String): AppReleaseDto? = transaction {
        AppReleases.selectAll().where { AppReleases.flavor eq normFlavor(flavor) }.firstOrNull()?.toDto()
    }

    /** Both flavors, for the portal (an empty slot where nothing is published yet). */
    fun all(): List<AppReleaseDto> = transaction {
        listOf("wareejiye", "habeeye").map { fl ->
            AppReleases.selectAll().where { AppReleases.flavor eq fl }.firstOrNull()?.toDto() ?: AppReleaseDto(flavor = fl)
        }
    }

    private fun ResultRow.toDto(): AppReleaseDto {
        val fl = this[AppReleases.flavor]
        val name = this[AppReleases.fileName]
        val onDisk = File(dirFor(fl), name).exists()
        return AppReleaseDto(
            flavor = fl, versionCode = this[AppReleases.versionCode], versionName = this[AppReleases.versionName],
            url = "downloads/$fl/$name", sha256 = this[AppReleases.sha256], sizeBytes = this[AppReleases.sizeBytes],
            notes = this[AppReleases.notes], mandatory = this[AppReleases.mandatory],
            uploadedAt = this[AppReleases.uploadedAt], uploadedBy = this[AppReleases.uploadedBy], available = onDisk
        )
    }
}
