package com.wareejiye.system.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * In-app self-update. Asks the Wareejiye server for the latest signed APK of this brand
 * ([BuildConfig.FLAVOR]), downloads it, verifies its SHA-256, and hands it to the system
 * installer. Only a newer build than the one running is ever offered; the APK is signed with
 * the same release key, so Android installs it in place and keeps all data and the login.
 */
object AppUpdate {

    data class Release(
        val versionCode: Int, val versionName: String, val url: String,
        val sha256: String, val sizeBytes: Long, val notes: String, val mandatory: Boolean,
    )

    /** The latest release for this brand, or null if none / already up to date / unreachable. */
    suspend fun check(ctx: Context): Release? = withContext(Dispatchers.IO) {
        runCatching {
            val base = BackendSync.serverUrl(ctx).trimEnd('/')
            val flavor = com.wareejiye.system.BuildConfig.FLAVOR
            val conn = (URL("$base/api/app/latest?flavor=$flavor").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"; connectTimeout = 10_000; readTimeout = 15_000
                setRequestProperty("Accept", "application/json")
            }
            if (conn.responseCode != 200) return@withContext null
            val j = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            if (!j.optBoolean("available", false)) return@withContext null
            val vc = j.optInt("version_code", 0)
            if (vc <= com.wareejiye.system.BuildConfig.VERSION_CODE) return@withContext null
            val rawUrl = j.optString("url")
            val url = if (rawUrl.startsWith("http")) rawUrl else "$base/${rawUrl.trimStart('/')}"
            Release(vc, j.optString("version_name"), url, j.optString("sha256"),
                j.optLong("size_bytes", 0L), j.optString("notes"), j.optBoolean("mandatory", false))
        }.getOrNull()
    }

    /** Download the APK to the private cache and verify its SHA-256. Returns the file, or null on failure. */
    suspend fun download(ctx: Context, rel: Release, onProgress: (Int) -> Unit = {}): File? = withContext(Dispatchers.IO) {
        runCatching {
            val dir = File(ctx.cacheDir, "updates").apply { mkdirs() }
            val out = File(dir, "update.apk")
            val conn = (URL(rel.url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"; connectTimeout = 15_000; readTimeout = 60_000
            }
            if (conn.responseCode != 200) return@withContext null
            val total = if (rel.sizeBytes > 0) rel.sizeBytes else conn.contentLengthLong
            val md = MessageDigest.getInstance("SHA-256")
            conn.inputStream.use { inp ->
                out.outputStream().use { o ->
                    val buf = ByteArray(64 * 1024); var done = 0L; var n: Int
                    while (inp.read(buf).also { n = it } >= 0) {
                        o.write(buf, 0, n); md.update(buf, 0, n); done += n
                        if (total > 0) onProgress(((done * 100) / total).toInt().coerceIn(0, 100))
                    }
                }
            }
            val sha = md.digest().joinToString("") { "%02x".format(it) }
            if (rel.sha256.isNotBlank() && !sha.equals(rel.sha256, ignoreCase = true)) { out.delete(); return@withContext null }
            out
        }.getOrNull()
    }

    /** On Android 8+ the user must allow this app to install apps; true once they have. */
    fun canInstall(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || ctx.packageManager.canRequestPackageInstalls()

    /** Open the system screen where the user grants "install unknown apps" for this app. */
    fun openInstallPermission(ctx: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching {
                ctx.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
    }

    /** Hand the downloaded APK to the system installer (the user taps the final Install). */
    fun install(ctx: Context, apk: File) {
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.updates", apk)
        ctx.startActivity(Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        })
    }
}
