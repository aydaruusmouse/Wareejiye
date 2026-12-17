package com.wareejiye.system.security

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.wareejiye.system.BuildConfig
import java.security.MessageDigest

/**
 * Runtime tamper check. A release build refuses to run unless it is signed with
 * the official release certificate, so a decompiled-and-re-signed clone will not
 * start. Debug builds (a different cert) are always trusted.
 *
 * This is a deterrent, not a guarantee: an expert could patch out the check.
 * Obfuscation (R8) is what makes that hard. Keep it paired with obfuscation.
 */
object AppIntegrity {

    // SHA-256 of the official release signing certificate (lower-case hex, no colons).
    private const val EXPECTED_CERT_SHA256 =
        "ba181cbe106c45e2238f65f04c4b7f1cb6c6d1e172dae4ff68b5d0fa205e1050"

    /** True if this build may run. Debug is always trusted; release must match the cert. */
    fun isTrusted(ctx: Context): Boolean {
        if (BuildConfig.DEBUG) return true
        return try {
            certSha256List(ctx).any { it.equals(EXPECTED_CERT_SHA256, ignoreCase = true) }
        } catch (_: Throwable) {
            // Unexpected read failure on an odd device: don't brick a legitimate user.
            true
        }
    }

    private fun certSha256List(ctx: Context): List<String> {
        val pm = ctx.packageManager
        val pkg = ctx.packageName
        val certBytes: List<ByteArray> =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                @Suppress("DEPRECATION")
                val info = pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES)
                val si = info.signingInfo
                when {
                    si == null -> emptyList()
                    si.hasMultipleSigners() -> si.apkContentsSigners.map { it.toByteArray() }
                    else -> si.signingCertificateHistory.map { it.toByteArray() }
                }
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES).signatures?.map { it.toByteArray() } ?: emptyList()
            }
        val md = MessageDigest.getInstance("SHA-256")
        return certBytes.map { b -> md.digest(b).joinToString("") { "%02x".format(it) } }
    }
}
