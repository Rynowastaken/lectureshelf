package com.ryno.classrecorder.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

class RecordingNamesTest {
    private fun name(pattern: String, course: String = "Media {room}", style: String = "yyyy-MM-dd") =
        RecordingNames.preview(pattern, style, course, "Studio", "Prof", "3", LocalDate.of(2026, 11, 18), "1015")

    @Test fun calendarFieldsAndLiteralTimetableValuesMatchTheWriter() {
        assertEquals("2026-11-18-Wed_Media {room}_Studio.m4a",
            name("{year}-{month}-{day}-{weekday}_{class}_{room}.M4A"))
    }
    @Test fun multilingualNamesEndAtACompleteUtf8Boundary() {
        assertEquals("課".repeat(40) + ".m4a", name("{class}XX", "課".repeat(100)))
        assertEquals("🎵".repeat(30) + ".m4a", name("{class}", "🎵".repeat(40)))
    }
    @Test fun preservesUnknownTokensAndSanitizesTheFinalComponent() {
        assertEquals("文門_{unknown}.m4a", name("文{class}/{unknown}", "門"))
        assertEquals("2026-11-18_1015_Media {room}.m4a", name("..."))
    }
    @Test fun unsupportedOrInvalidPersistedStylesFallBackAsTheWriterDoes() {
        assertEquals("2026-11-18.m4a", name("{date}", style = "yyyyMMddHH"))
        assertEquals("2026-11-18.m4a", name("{date}", style = "{"))
        assertEquals("Nov 18.m4a", name("{date}", style = "MMM dd"))
        assertEquals("2026-11-18 Wed", RecordingNames.styleExample("yyyy-MM-dd EEE"))
    }
}
