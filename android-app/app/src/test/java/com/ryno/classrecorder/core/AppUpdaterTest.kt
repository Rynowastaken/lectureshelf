package com.ryno.classrecorder.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdaterTest {

    @Test
    fun comparesSemanticVersionsNumerically() {
        assertTrue(AppUpdater.isNewerVersion("v0.3.4", "0.3.3"))
        assertTrue(AppUpdater.isNewerVersion("v0.3.10", "0.3.3"))
        assertTrue(AppUpdater.isNewerVersion("v0.4.0", "0.3.9"))
        assertTrue(AppUpdater.isNewerVersion("1.0.0", "0.9.9"))
        assertTrue(AppUpdater.isNewerVersion("v0.3.4", "0.3.3-uitest"))

        assertFalse(AppUpdater.isNewerVersion("v0.3.3", "0.3.3"))
        assertFalse(AppUpdater.isNewerVersion("0.3.3", "0.3.3-uitest"))
        assertFalse(AppUpdater.isNewerVersion("v0.3.2", "0.3.3"))
        assertFalse(AppUpdater.isNewerVersion("v0.2.9", "0.3.0"))
    }

    @Test
    fun enforcesHttpsAndTrustedGitHubHosts() {
        assertTrue(AppUpdater.isTrustedDownloadUrl("https://github.com/Rynowastaken/lectureshelf/releases/download/v0.3.8/app.apk"))
        assertTrue(AppUpdater.isTrustedDownloadUrl("https://github.com:443/Rynowastaken/lectureshelf/releases/download/v0.3.8/app.apk"))
        assertTrue(AppUpdater.isTrustedDownloadUrl("https://objects.githubusercontent.com/github-production-release-asset-123/app.apk"))
        assertTrue(AppUpdater.isTrustedDownloadUrl("https://release-assets.githubusercontent.com/file.apk"))

        assertFalse(AppUpdater.isTrustedDownloadUrl("http://github.com/Rynowastaken/lectureshelf/releases/download/v0.3.8/app.apk"))
        assertFalse(AppUpdater.isTrustedDownloadUrl("http://objects.githubusercontent.com/app.apk"))
        assertFalse(AppUpdater.isTrustedDownloadUrl("https://github.com.evil.example/app.apk"))
        assertFalse(AppUpdater.isTrustedDownloadUrl("https://evilgithub.com/app.apk"))
        assertFalse(AppUpdater.isTrustedDownloadUrl("https://githubusercontent.com/app.apk"))
        assertFalse(AppUpdater.isTrustedDownloadUrl("https://.githubusercontent.com/app.apk"))
        assertFalse(AppUpdater.isTrustedDownloadUrl("https://user@github.com/app.apk"))
        assertFalse(AppUpdater.isTrustedDownloadUrl("https://github.com:8443/app.apk"))
        assertFalse(AppUpdater.isTrustedDownloadUrl("https://example.com/app.apk"))
        assertFalse(AppUpdater.isTrustedDownloadUrl("not a url"))
    }

    @Test
    fun resolvesRelativeRedirectLocationsBeforeValidation() {
        val base = "https://github.com/Rynowastaken/lectureshelf/releases/download/v0.3.8/app.apk"
        val resolvedRelative = AppUpdater.resolveRedirectUrl(base, "/Rynowastaken/lectureshelf/releases/download/v0.3.9/app.apk")
        assertEquals("https://github.com/Rynowastaken/lectureshelf/releases/download/v0.3.9/app.apk", resolvedRelative)
        assertTrue(AppUpdater.isTrustedDownloadUrl(resolvedRelative))

        val resolvedAbsoluteUntrusted = AppUpdater.resolveRedirectUrl(base, "https://evil.example/app.apk")
        assertFalse(AppUpdater.isTrustedDownloadUrl(resolvedAbsoluteUntrusted))
    }

    @Test
    fun sanitizesApkFileNamesAndStripsLeadingDots() {
        assertEquals("LectureShelf-v0.3.8-arm64.apk", AppUpdater.sanitizeApkFileName("LectureShelf-v0.3.8-arm64.apk", "0.3.8"))
        assertEquals("hidden.apk", AppUpdater.sanitizeApkFileName("...hidden.apk", "0.3.8"))
        assertEquals("_evil.apk", AppUpdater.sanitizeApkFileName("../evil.apk", "0.3.8"))
        assertEquals("a_b_c.apk", AppUpdater.sanitizeApkFileName("a/b\\c.apk", "0.3.8"))
        assertEquals("LectureShelf-0.3.8.apk", AppUpdater.sanitizeApkFileName("..", "0.3.8"))
        assertEquals("LectureShelf-0.3.8.apk", AppUpdater.sanitizeApkFileName("...", "0.3.8"))
        assertEquals("LectureShelf-0.3.8.apk", AppUpdater.sanitizeApkFileName(".apk", "0.3.8"))
        assertEquals("LectureShelf-0.3.8.apk", AppUpdater.sanitizeApkFileName("   ", "0.3.8"))
        assertEquals("LectureShelf-0.3.8.apk", AppUpdater.sanitizeApkFileName("not-an-apk.txt", "0.3.8"))
    }
}
