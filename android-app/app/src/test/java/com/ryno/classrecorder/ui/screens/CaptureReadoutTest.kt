package com.ryno.classrecorder.ui.screens

import com.ryno.classrecorder.core.CourseSlot
import com.ryno.classrecorder.core.TimeSlotRow
import com.ryno.classrecorder.core.UnifiedSchedule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CaptureReadoutTest {
    @Test fun storageCategoryIsNotARecordingTitle() {
        assertNull(liveCaptureCourseName("Uncategorized"))
        assertNull(liveCaptureCourseName("  "))
        assertEquals("會計學", liveCaptureCourseName("會計學"))
    }

    @Test fun sameNameKeepsItsRealSectionAndPeriod() {
        val lab = CourseSlot("Accounting", teacher = "Lin", room = "204")
        val seminar = CourseSlot("Accounting", teacher = "Chou", room = "101")
        val schedule = UnifiedSchedule("Test", "", listOf(
            TimeSlotRow("lab", "08:10~09:00", listOf(lab, null, lab)),
            TimeSlotRow("afternoon", "13:10~14:00", listOf(null, lab)),
            TimeSlotRow("seminar", "11:10~12:00", listOf(null, null, seminar))
        ))
        val options = captureCourseOptions(schedule)
        assertEquals(3, options.size)
        assertEquals("Mon/Wed 08:10–09:00", options.single { it.slot == "lab" }.whenLabel)
        assertEquals(lab, options.single { it.slot == "afternoon" }.course)
        assertEquals(seminar, options.single { it.slot == "seminar" }.course)
    }

    @Test fun samePeriodWithDifferentTimesKeepsBothTimeRanges() {
        val course = CourseSlot("Physics")
        val schedule = UnifiedSchedule("Test", "", listOf(
            TimeSlotRow("1", "09:00~10:00", listOf(course, null, course)),
            TimeSlotRow("1", "14:00~15:00", listOf(null, course))
        ))
        assertEquals("Mon/Wed 09:00–10:00 · Tue 14:00–15:00", captureCourseOptions(schedule).single().whenLabel)
    }

    @Test fun noTimetableGivesNoFabricatedClass() {
        assertEquals(emptyList<CaptureCourseOption>(), captureCourseOptions(null))
        val empty = UnifiedSchedule("Test", "", listOf(TimeSlotRow("1", "", listOf(null, CourseSlot("  ")))))
        assertEquals(emptyList<CaptureCourseOption>(), captureCourseOptions(empty))
    }
}
