package com.flix.sender

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import org.json.JSONObject

class UpdateFileProvider : FileProvider()

internal data class AndroidRelease(
    val versionCode: Long,
    val versionName: String,
    val minSdk: Int,
    val byteCount: Long,
    val sha256: String,
    val notes: String,
) {
    companion object {
        fun parse(json: JSONObject): AndroidRelease? {
            if (!json.getBoolean("available")) return null
            return runCatching {
                require(json.getString("packageName") == "com.flix.sender")
                AndroidRelease(json.getLong("versionCode").also { require(it in 1..Int.MAX_VALUE) },
                    json.getString("versionName").also { require(it.isNotBlank() && it.length <= 80) },
                    json.getInt("minSdk").also { require(it >= 26) },
                    json.getLong("byteCount").also { require(it in 1..128L * 1024 * 1024) },
                    json.getString("sha256").also { require(fingerprintPattern.matches(it)) },
                    json.getString("notes").also { require(it.toByteArray().size <= 8192) })
            }.getOrElse { throw IOException("Your Mac published invalid update details.") }
        }
    }
}

@Suppress("DEPRECATION")
internal object ApkUpdates {
    fun installed(context: Context): PackageInfo = context.packageManager.getPackageInfo(context.packageName,
        if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES)

    fun version(info: PackageInfo): Long = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()

    private fun signers(info: PackageInfo): Set<String> {
        val certificates = if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.apkContentsSigners else info.signatures
        return certificates.orEmpty().map { MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).hex() }.toSet()
    }

    fun verify(context: Context, file: File, release: AndroidRelease) {
        if (file.length() != release.byteCount) throw IOException("The downloaded update size changed.")
        val hash = file.inputStream().use { input ->
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
            digest.digest().hex()
        }
        if (hash != release.sha256) throw IOException("The downloaded update failed its SHA-256 check.")
        val archive = context.packageManager.getPackageArchiveInfo(file.path,
            if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES)
            ?: throw IOException("This file is not an Android app.")
        val current = installed(context)
        if (archive.packageName != context.packageName || version(archive) != release.versionCode ||
            version(archive) <= version(current)) throw IOException("This isn't a newer Flix update.")
        if (signers(archive).isEmpty() || signers(archive) != signers(current))
            throw IOException("The update was signed with a different key. Keep using your installed Flix.")
        if (release.minSdk > Build.VERSION.SDK_INT || (archive.applicationInfo?.minSdkVersion ?: Int.MAX_VALUE) > Build.VERSION.SDK_INT)
            throw IOException("This update needs a newer Android version.")
    }

    fun installer(context: Context, file: File): Intent =
        Intent(Intent.ACTION_VIEW).setDataAndType(
            FileProvider.getUriForFile(context, "${context.packageName}.updates", file),
            "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

    fun permission(context: Context) = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
        Uri.parse("package:${context.packageName}"))
}

internal fun Context.pairedMac(): PairedMac? = runCatching {
    val prefs = getSharedPreferences("paired-mac", Context.MODE_PRIVATE)
    PairedMac(requireNotNull(prefs.getString("fingerprint", null)),
        requireNotNull(prefs.getString("token", null)), requireNotNull(prefs.getString("name", null)),
        Endpoint(requireNotNull(prefs.getString("host", null)), prefs.getInt("port", 0)))
}.getOrNull()
