package com.ryno.classrecorder.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CaptureMarksTest {
    @Test fun roundTripsSecondsAndCaptions() {
        assertEquals("[00:00]", CaptureMarks.formatLine(-10L, ""))
        assertEquals(0L to "", CaptureMarks.parseLine("[00:00]"))
        val line = CaptureMarks.formatLine(3_662_999L, " 民法\r\n複習 ")
        assertEquals("[1:01:02] 民法 複習", line)
        assertEquals(3_662_000L to "民法 複習", CaptureMarks.parseLine(line))
        assertEquals(65_000L to "", CaptureMarks.parseLine("[01:05]\r"))
    }

    @Test fun preservesFreeFormAndRejectsBadTimestamps() {
        for (line in listOf("no timestamp", "see [00:37]", "[1:65:02]", "[00:78]", "[01:01]word", "[99999999999999999999:00:00]")) {
            assertNull(line, CaptureMarks.parseLine(line))
        }
    }
}
