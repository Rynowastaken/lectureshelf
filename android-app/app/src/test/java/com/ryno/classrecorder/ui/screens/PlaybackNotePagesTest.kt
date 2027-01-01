package com.ryno.classrecorder.ui.screens

import org.junit.Assert.*
import org.junit.Test

class PlaybackNotePagesTest {
    @Test fun largeDraftRoundTripsWithUnicodeBoundaryAndNoDroppedWhitespace() {
        val text = "z".repeat(8191) + "🎧" + " 你\n".repeat(250_000) + "  "
        val pages = PlaybackNotePages.chunks(text)
        assertEquals(text, pages.joinToString(""))
        assertTrue(pages.all { it.length <= PlaybackNotePages.EDIT_PAGE_CHARS })
        assertTrue(pages.none { it.lastOrNull()?.isHighSurrogate() == true || it.firstOrNull()?.isLowSurrogate() == true })
        assertEquals(listOf(""), PlaybackNotePages.chunks(""))
    }

    @Test fun notesRemainPageableWithBoundedLayouts() {
        val text = (1..57).joinToString("\n") { n -> if (n == 1) "x".repeat(65_000) else "Note $n" }
        val first = PlaybackNotePages.preview(text, 0)
        assertEquals(24, first.lines.size)
        assertTrue(first.hasNext)
        assertTrue(first.lines.first().length <= PlaybackNotePages.PREVIEW_CHARS + 1)
        val last = PlaybackNotePages.preview(text, 2)
        assertEquals("Note 57", last.lines.last())
        assertFalse(last.hasNext)
    }

    @Test fun thousandsOfTimestampsUseBoundedMarkersAndIgnoreInvalidTimes() {
        val notes = "[00:07] baseline\n".repeat(5_000) + "[90:00] outside\n[00:02] intro"
        assertEquals(listOf(2000L,7000L), PlaybackNotePages.markers(notes, 20_000))
    }
}
