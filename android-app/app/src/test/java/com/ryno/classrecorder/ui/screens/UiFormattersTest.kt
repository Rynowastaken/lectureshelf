package com.ryno.classrecorder.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Test

class UiFormattersTest {
    @Test
    fun normalizesTimeRangesToEnDash() {
        assertEquals("08:10–09:00", UiFormatters.formatTimeRange("08:10~09:00"))
        assertEquals("13:25–14:15", UiFormatters.formatTimeRange("13:25 - 14:15"))
        assertEquals("14:20–15:10", UiFormatters.formatTimeRange("14:20-15:10"))
        assertEquals("", UiFormatters.formatTimeRange("   "))
        assertEquals("19:00", UiFormatters.formatTimeRange("19:00"))
    }

    @Test
    fun previewsFilenameWithAllSupportedTokensAndTypos() {
        val out = UiFormatters.previewFilename(
            template = "{class} {date} - {lession number} ({room})",
            dateFormat = "yyyy-MM-dd",
            courseName = "民法",
            room = "3806"
        )
        assertEquals("民法 2026-11-18 - 1 (3806).m4a", out)
        val slashCourse = UiFormatters.previewFilename(
            template = "{class}_{date}",
            dateFormat = "MM-dd",
            courseName = "C++/Web: Lab"
        )
        assertEquals("C++_Web_ Lab_11-18.m4a", slashCourse)
    }

    @Test
    fun previewsFilenameUsesGenericEnglishDefaults() {
        val out = UiFormatters.previewFilename(
            template = "{class} - {room} - {teacher}",
            dateFormat = "yyyy-MM-dd"
        )
        assertEquals("Intro to Algorithms - Room 204 - Instructor.m4a", out)
    }

    @Test
    fun sanitizesWindowsReservedNamesAndCapsLength() {
        assertEquals("CON_", UiFormatters.sanitizePathSegment("CON"))
        assertEquals("prn_", UiFormatters.sanitizePathSegment("prn"))
        assertEquals("aux_", UiFormatters.sanitizePathSegment("aux"))
        assertEquals("NUL_", UiFormatters.sanitizePathSegment("NUL"))
        assertEquals("com1_", UiFormatters.sanitizePathSegment("com1"))
        assertEquals("COM9_", UiFormatters.sanitizePathSegment("COM9"))
        assertEquals("lpt1_", UiFormatters.sanitizePathSegment("lpt1"))
        assertEquals("LPT9_", UiFormatters.sanitizePathSegment("LPT9"))
        assertEquals("NUL_.m4a", UiFormatters.sanitizePathSegment("NUL.m4a"))
        assertEquals("CONSOLE", UiFormatters.sanitizePathSegment("CONSOLE"))

        val longName = "a".repeat(150)
        val sanitized = UiFormatters.sanitizePathSegment(longName)
        assertEquals(100, sanitized.length)
        assertEquals("a".repeat(100), sanitized)
    }

    @Test
    fun formatsDurationTabular() {
        assertEquals("00:05", UiFormatters.formatDuration(5_200L))
        assertEquals("48:12", UiFormatters.formatDuration((48 * 60 + 12) * 1000L))
        assertEquals("1:02:03", UiFormatters.formatDuration((3600 + 120 + 3) * 1000L))
    }

    @Test
    fun formatsFileSizeCleanly() {
        assertEquals("0 KB", UiFormatters.formatFileSize(0L))
        assertEquals("42 KB", UiFormatters.formatFileSize(42 * 1024L))
        assertEquals("2.5 MB", UiFormatters.formatFileSize((2.5 * 1024 * 1024).toLong()))
    }

    @Test
    fun sanitizesSlashesAndDeduplicatesZipEntryPaths() {
        val used = mutableSetOf<String>()
        assertEquals(
            "C++_Java/lecture_2026-11-18.m4a",
            UiFormatters.buildUniqueZipEntryPath("C++/Java", "lecture_2026-11-18.m4a", used)
        )
        assertEquals(
            "C++_Java/lecture_2026-11-18_2.m4a",
            UiFormatters.buildUniqueZipEntryPath("C++/Java", "lecture_2026-11-18.m4a", used)
        )
        assertEquals(
            "Uncategorized/clip_3.m4a",
            run {
                UiFormatters.buildUniqueZipEntryPath("", "clip.m4a", used)
                UiFormatters.buildUniqueZipEntryPath("  ", "clip.m4a", used)
                UiFormatters.buildUniqueZipEntryPath("", "clip.m4a", used)
            }
        )
    }
}
