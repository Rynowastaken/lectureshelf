package com.ryno.classrecorder.ui.screens

import com.ryno.classrecorder.core.RecordingRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class LibraryPresentationTest {
    // Metadata only; tests never read or mutate actual audio.
    private fun rec(id: String, course: String, time: Long) = RecordingRecord(
        id = id, filePath = "", courseName = course, teacher = "", room = "", slot = "",
        startedAt = time, durationMs = 1000L, status = "saved", notes = "", tags = emptyList()
    )
    private val a = rec("a", "History", 1)
    private val b = rec("b", "Physics", 3).copy(room = "R4", teacher = "Lin", notes = "Homework", tags = listOf("Lab"))
    private val c = rec("c", "History", 2)
    private val unnamed = rec("d", " ", 0)

    @Test fun groupsFollowMostRecentLectureAndKeepUnknownCourses() {
        val all = LibraryPresentation.filter(listOf(a, b, c, unnamed), "", null)
        val groups = LibraryPresentation.groupByCourse(all)
        assertEquals(listOf("Physics", "History", "Uncategorized"), groups.keys.toList())
        assertEquals(listOf(c, a), groups["History"])
    }

    @Test fun resultSearchHonorsCourseAndAllSupportedMetadata() {
        val all = listOf(a, b, c, unnamed)
        listOf(" phySICS ", "lin", "WORK", "R4", "LAB").forEach { q ->
            assertEquals(listOf(b), LibraryPresentation.filter(all, q, null))
        }
        assertEquals(emptyList<RecordingRecord>(), LibraryPresentation.filter(all, "physics", "History"))
        assertEquals(listOf(unnamed), LibraryPresentation.filter(all, "", "Uncategorized"))
    }

    @Test fun twoOrMoreCanReorderInBothDirectionsWithoutModifyingOriginals() {
        val original = listOf(a, b)
        assertEquals(listOf(b, a), LibraryPresentation.move(original, "a", 1))
        assertEquals(listOf(b, a), LibraryPresentation.move(original, "b", -1))
        assertEquals(original, listOf(a, b))
        assertEquals(listOf(a, c, b), LibraryPresentation.move(listOf(a,b,c), "b", 1))
    }

    @Test fun invalidReorderIsANoOp() {
        assertNull(LibraryPresentation.move(listOf(a, b), "a", -1))
        assertNull(LibraryPresentation.move(listOf(a, b), "b", 1))
        assertNull(LibraryPresentation.move(listOf(a), "stale", 1))
        assertNull(LibraryPresentation.move(emptyList(), "a", 1))
    }
    @Test fun humanDurationsUseClearUnitsWithoutNegativeValues() {
        assertEquals("0 sec", LibraryPresentation.durationLabel(-1L))
        assertEquals("31 sec", LibraryPresentation.durationLabel(31_000L))
        assertEquals("2 min", LibraryPresentation.durationLabel(110_000L))
        assertEquals("1 h", LibraryPresentation.durationLabel(3_600_000L))
        assertEquals("1 h 48 min", LibraryPresentation.durationLabel(6_480_000L))
    }

    @Test fun recordingDatesUseRelativeLabelsAndDeterministicOlderDate() {
        val today = LocalDate.of(2027, 1, 1)
        assertEquals("Today", LibraryPresentation.dayLabel(today, today))
        assertEquals("Yesterday", LibraryPresentation.dayLabel(today.minusDays(1), today))
        assertEquals("Wed, Dec 30", LibraryPresentation.dayLabel(today.minusDays(2), today))
    }

    @Test fun groupSummaryUsesSingularPluralAndHumanDuration() {
        assertEquals("1 recording · 1 sec", LibraryPresentation.summary(listOf(a)))
        assertEquals("2 recordings · 2 sec", LibraryPresentation.summary(listOf(a,b)))
    }
}
