package com.ryno.classrecorder.ui.screens

import com.ryno.classrecorder.core.CourseSlot
import com.ryno.classrecorder.core.TimeSlotRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ManualTimeSuggestionTest {
    private fun classAt(slot: String, day: Int, start: String, end: String, manual: Boolean = false) =
        TimeSlotRow(slot, "$start~$end", List(7) { if (it == day) CourseSlot(slot) else null }, manual)

    @Test fun suggestsOneHourOnAnEmptySelectedDay() {
        assertEquals(ManualTimeWindow(540, 600), suggestManualTime(emptyList(), 4, 540))
        val otherDay = classAt("Monday", 0, "08:00", "12:00")
        assertEquals(ManualTimeWindow(540, 600), suggestManualTime(listOf(otherDay), 4, 540))
    }

    @Test fun picksNearestNonOverlappingGapWithOutOfOrderAndOverlappingRows() {
        val classes = listOf(classAt("Second", 2, "10:00", "11:00"),
            classAt("First", 2, "08:00", "10:30"), classAt("Third", 2, "12:00", "13:00"))
        val proposal = suggestManualTime(classes, 2, 9 * 60)!!
        assertEquals(ManualTimeWindow(11 * 60, 12 * 60), proposal)
        assertNull(manualTimeConflict(classes, 2, proposal.start, proposal.end))
    }

    @Test fun shortGapAndFullDayAreHandledWithoutOverlapsOrMidnight() {
        val classes = listOf(classAt("Early", 1, "00:00", "12:00"),
            classAt("Late", 1, "12:15", "23:59"))
        assertEquals(ManualTimeWindow(720, 735), suggestManualTime(classes, 1, 9 * 60))
        assertNull(suggestManualTime(listOf(classAt("All day", 1, "00:00", "23:59")), 1, 9 * 60))
    }

    @Test fun editIgnoresOnlyItsOwnManualClassAndRejectsRealOverlap() {
        val rows = listOf(classAt("local", 4, "09:00", "10:00", manual = true),
            classAt("imported", 4, "10:00", "11:00"))
        assertNull(manualTimeConflict(rows, 4, 540, 600, exceptManual = "local"))
        assertNotNull(manualTimeConflict(rows, 4, 540, 600))
        assertNotNull(manualTimeConflict(rows, 4, 570, 630, exceptManual = "local"))
        assertNotNull(manualTimeConflict(rows, 4, 600, 660, exceptManual = "imported"))
        assertNull(manualTimeConflict(rows, 5, 600, 660))
        assertTrue(manualTimeConflict(rows, 4, 660, 600)!!.contains("later"))
        assertEquals("08:05", manualClockLabel(485))
        assertEquals("23:59", manualClockLabel(1440))
    }
}
