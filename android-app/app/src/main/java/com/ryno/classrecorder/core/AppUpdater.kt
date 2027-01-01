package com.ryno.classrecorder.core

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.SigningInfo
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import java.util.Locale

data class AppUpdateInfo(
    val versionTag: String,
    val title: String,
    val releaseNotes: String,
    val apkName: String,
    val apkDownloadUrl: String,
    val apkSizeBytes: Long,
    val htmlUrl: String
) {
    val cleanVersion: String get() = versionTag.trim().removePrefix("v").removePrefix("V")
}

sealed interface UpdateCheckResult {
    data class UpdateAvailable(val update: AppUpdateInfo) : UpdateCheckResult
    data class UpToDate(val latestVersion: String) : UpdateCheckResult
    data class Error(val message: String) : UpdateCheckResult
}

sealed interface InstallLaunchResult {
    data object Launched : InstallLaunchResult
    data class NeedsInstallPermission(val settingsIntent: Intent) : InstallLaunchResult
    data class Error(val message: String) : InstallLaunchResult
}

/**
 * Lightweight, zero-dependency GitHub Releases updater for LectureShelf.
 */
object AppUpdater {

    const val GITHUB_OWNER = "Rynowastaken"
    const val GITHUB_REPO = "lectureshelf"
    private const val LATEST_RELEASE_API =
        "https://api.github.com/repos/$GITHUB_OWNER/$GITHUB_REPO/releases/latest"
    private const val USER_AGENT = "LectureShelf-Android-Updater"
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 20_000
    private const val MAX_RELEASE_JSON_BYTES = 1 * 1024 * 1024 // 1 MiB
    private const val MAX_APK_BYTES = 200L * 1024L * 1024L // 200 MiB

    fun currentVersionName(context: Context): String = runCatching {
        val pkg = context.packageName
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getPackageInfo(
                pkg,
                PackageManager.PackageInfoFlags.of(0)
            ).versionName
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(pkg, 0).versionName
        }
    }.getOrNull().orEmpty().ifBlank { "0.0.0" }

    fun checkForUpdate(currentVersion: String): UpdateCheckResult {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(LATEST_RELEASE_API).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", USER_AGENT)
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                return UpdateCheckResult.Error("GitHub returned error $code. Try again later.")
            }
            if (conn.contentLengthLong > MAX_RELEASE_JSON_BYTES) {
                return UpdateCheckResult.Error("Update information is too large.")
            }
            val body = conn.inputStream.use { readBoundedUtf8(it, MAX_RELEASE_JSON_BYTES) }
            val release = parseReleaseJson(body)
                ?: return UpdateCheckResult.Error("The latest release has no Android installer.")

            if (isNewerVersion(release.versionTag, currentVersion)) {
                UpdateCheckResult.UpdateAvailable(release)
            } else {
                UpdateCheckResult.UpToDate(release.cleanVersion)
            }
        } catch (e: Exception) {
            UpdateCheckResult.Error("Couldn't read update information from GitHub. Try again.")
        } finally {
            conn?.disconnect()
        }
    }

    fun downloadApk(
        context: Context,
        update: AppUpdateInfo,
        onProgress: (Int) -> Unit
    ): Result<File> {
        var conn: HttpURLConnection? = null
        var partFile: File? = null
        return try {
            if (!isTrustedDownloadUrl(update.apkDownloadUrl)) {
                return Result.failure(SecurityException("Untrusted APK download URL"))
            }
            val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
            val canonicalUpdatesDir = updatesDir.canonicalFile
            val safeName = sanitizeApkFileName(update.apkName, update.cleanVersion)
            val finalFile = File(canonicalUpdatesDir, safeName).canonicalFile
            val candidatePartFile = File(canonicalUpdatesDir, "$safeName.part").canonicalFile
            if (finalFile.parentFile != canonicalUpdatesDir ||
                candidatePartFile.parentFile != canonicalUpdatesDir
            ) {
                return Result.failure(SecurityException("Invalid APK destination path"))
            }
            partFile = candidatePartFile

            // Clean older cached APKs so cache doesn't grow unbounded.
            updatesDir.listFiles()?.forEach { old ->
                if (old.name != finalFile.name && old.name != candidatePartFile.name) {
                    runCatching { old.delete() }
                }
            }

            conn = openFollowingRedirects(update.apkDownloadUrl)
            val code = conn.responseCode
            if (code !in 200..299) {
                return Result.failure(IllegalStateException("Server returned error $code"))
            }

            val totalBytes = conn.contentLengthLong.takeIf { it > 0L } ?: update.apkSizeBytes
            if (totalBytes > MAX_APK_BYTES) {
                return Result.failure(IllegalStateException("The update file exceeds the size limit."))
            }

            var downloaded = 0L
            var lastReportedPct = -1

            BufferedInputStream(conn.inputStream, 64 * 1024).use { input ->
                FileOutputStream(candidatePartFile).use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        downloaded += read
                        if (downloaded > MAX_APK_BYTES) {
                            throw IllegalStateException("The update file exceeds the size limit.")
                        }
                        output.write(buf, 0, read)
                        if (totalBytes > 0L) {
                            val pct = ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 100)
                            if (pct != lastReportedPct) {
                                lastReportedPct = pct
                                onProgress(pct)
                            }
                        }
                    }
                    output.flush()
                }
            }

            if (downloaded <= 0L) {
                runCatching { candidatePartFile.delete() }
                return Result.failure(IllegalStateException("Downloaded APK is empty"))
            }
            if (totalBytes > 0L && downloaded != totalBytes) {
                runCatching { candidatePartFile.delete() }
                return Result.failure(
                    IllegalStateException("Incomplete APK download ($downloaded of $totalBytes bytes)")
                )
            }

            val verificationError = verifyApkPackageAndSignature(context, candidatePartFile)
            if (verificationError != null) {
                runCatching { candidatePartFile.delete() }
                return Result.failure(SecurityException(verificationError))
            }

            if (finalFile.exists()) finalFile.delete()
            if (!candidatePartFile.renameTo(finalFile)) {
                candidatePartFile.copyTo(finalFile, overwrite = true)
                candidatePartFile.delete()
            }
            onProgress(100)
            Result.success(finalFile)
        } catch (e: Exception) {
            runCatching { partFile?.delete() }
            Result.failure(e)
        } finally {
            conn?.disconnect()
        }
    }

    fun installApk(context: Context, apkFile: File): InstallLaunchResult {
        if (!apkFile.exists() || apkFile.length() <= 0L) {
            return InstallLaunchResult.Error("Downloaded APK is missing")
        }
        val verificationError = verifyApkPackageAndSignature(context, apkFile)
        if (verificationError != null) {
            runCatching { apkFile.delete() }
            return InstallLaunchResult.Error(verificationError)
        }
        if (!context.packageManager.canRequestPackageInstalls()) {
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            return InstallLaunchResult.NeedsInstallPermission(intent)
        }
        return try {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                apkFile
            )
            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(installIntent)
            InstallLaunchResult.Launched
        } catch (e: Exception) {
            InstallLaunchResult.Error("Could not open installer: ${e.message ?: "unknown error"}")
        }
    }

    private fun openFollowingRedirects(url: String, maxHops: Int = 5): HttpURLConnection {
        var currentUrl = url
        repeat(maxHops) {
            if (!isTrustedDownloadUrl(currentUrl)) {
                throw SecurityException("Untrusted download URL")
            }
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("User-Agent", USER_AGENT)
            }
            val code = conn.responseCode
            if (code in setOf(301, 302, 303, 307, 308)) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) throw IllegalStateException("Redirect missing Location header")
                currentUrl = resolveRedirectUrl(currentUrl, loc)
                if (!isTrustedDownloadUrl(currentUrl)) {
                    throw SecurityException("Redirected to untrusted download URL")
                }
            } else {
                return conn
            }
        }
        throw IllegalStateException("Too many redirects while downloading APK")
    }

    internal fun resolveRedirectUrl(currentUrl: String, location: String): String =
        URL(URL(currentUrl), location).toString()

    internal fun isTrustedDownloadUrl(rawUrl: String): Boolean {
        val uri = try {
            URI(rawUrl.trim())
        } catch (_: Exception) {
            return false
        }
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        if (uri.userInfo != null) return false
        if (uri.port != -1 && uri.port != 443) return false
        val host = uri.host?.lowercase(Locale.ROOT)?.trimEnd('.') ?: return false
        if (host.isEmpty()) return false
        if (host == "github.com") return true
        val suffix = ".githubusercontent.com"
        if (!host.endsWith(suffix)) return false
        val sub = host.removeSuffix(suffix)
        return sub.isNotEmpty() && !sub.startsWith('.') && !sub.endsWith('.')
    }

    internal fun sanitizeApkFileName(rawName: String, fallbackVersion: String): String {
        val cleaned = rawName
            .replace(Regex("""[^A-Za-z0-9._-]"""), "_")
            .trimStart('.')
        val safeVersion = fallbackVersion
            .replace(Regex("""[^A-Za-z0-9._-]"""), "_")
            .trimStart('.')
            .ifBlank { "update" }
        val fallback = "LectureShelf-$safeVersion.apk"
        return if (cleaned.isBlank() || !cleaned.endsWith(".apk", ignoreCase = true) ||
            cleaned.equals(".apk", ignoreCase = true)
        ) {
            fallback
        } else {
            cleaned
        }
    }

    private fun readBoundedUtf8(input: InputStream, maxBytes: Int): String {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8 * 1024)
        var total = 0
        while (true) {
            val read = input.read(buf)
            if (read <= 0) break
            total += read
            if (total > maxBytes) {
                throw IllegalStateException("Update information is too large.")
            }
            out.write(buf, 0, read)
        }
        return out.toString(Charsets.UTF_8.name())
    }

    private fun verifyApkPackageAndSignature(context: Context, apkFile: File): String? {
        val pm = context.packageManager
        val archiveInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(
                apkFile.absolutePath,
                PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
            )
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)
        } ?: return "Downloaded file is not a valid Android APK"

        if (archiveInfo.packageName != context.packageName) {
            return "APK package name mismatch (${archiveInfo.packageName})"
        }

        val installedInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(
                context.packageName,
                PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
            )
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        }

        val installedDigests = extractSigningCertSha256(installedInfo.signingInfo)
        val archiveDigests = extractSigningCertSha256(archiveInfo.signingInfo)
        if (installedDigests.isEmpty() || archiveDigests.isEmpty()) {
            return "Couldn't verify the update signature. Installation blocked."
        }
        if (installedDigests != archiveDigests) {
            return "The update signature doesn't match your installed app. Installation blocked."
        }
        return null
    }

    private fun extractSigningCertSha256(signingInfo: SigningInfo?): Set<String> {
        if (signingInfo == null) return emptySet()
        val signers = signingInfo.apkContentsSigners?.takeIf { it.isNotEmpty() }
            ?: signingInfo.signingCertificateHistory
            ?: return emptySet()
        val digest = MessageDigest.getInstance("SHA-256")
        return signers.map { sig ->
            digest.digest(sig.toByteArray()).joinToString("") { "%02x".format(it) }
        }.toSet()
    }

    internal fun parseReleaseJson(rawJson: String): AppUpdateInfo? {
        val obj = JSONObject(rawJson)
        val tag = obj.optString("tag_name").trim()
        if (tag.isEmpty()) return null
        val assets = obj.optJSONArray("assets") ?: return null

        var bestName = ""
        var bestUrl = ""
        var bestSize = 0L
        var bestScore = -1

        for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            val name = asset.optString("name").trim()
            val url = asset.optString("browser_download_url").trim()
            if (!name.endsWith(".apk", ignoreCase = true) || !isTrustedDownloadUrl(url)) continue
            val score = when {
                name.contains("arm64", ignoreCase = true) -> 2
                else -> 1
            }
            if (score > bestScore) {
                bestScore = score
                bestName = name
                bestUrl = url
                bestSize = asset.optLong("size", 0L)
            }
        }
        if (bestUrl.isEmpty()) return null

        val htmlUrl = obj.optString("html_url").trim().takeIf { isTrustedDownloadUrl(it) }.orEmpty()
        return AppUpdateInfo(
            versionTag = tag,
            title = obj.optString("name").trim().ifEmpty { "LectureShelf $tag" },
            releaseNotes = obj.optString("body").trim(),
            apkName = bestName,
            apkDownloadUrl = bestUrl,
            apkSizeBytes = bestSize,
            htmlUrl = htmlUrl
        )
    }

    /**
     * Numeric semver comparison (`v0.3.10 > 0.3.3`, `v0.3.3 == 0.3.3-uitest`).
     */
    fun isNewerVersion(latestTag: String, currentVersion: String): Boolean {
        val latest = parseSemverTuple(latestTag)
        val current = parseSemverTuple(currentVersion)
        val maxLen = maxOf(latest.size, current.size)
        for (i in 0 until maxLen) {
            val l = latest.getOrElse(i) { 0 }
            val c = current.getOrElse(i) { 0 }
            if (l != c) return l > c
        }
        return false
    }

    private fun parseSemverTuple(raw: String): List<Int> {
        val core = raw.trim()
            .removePrefix("v")
            .removePrefix("V")
            .substringBefore('-')
            .substringBefore('+')
        if (core.isEmpty()) return listOf(0)
        return core.split('.').map { part ->
            part.takeWhile { it.isDigit() }.toIntOrNull() ?: 0
        }
    }
}
