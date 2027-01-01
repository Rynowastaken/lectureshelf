package com.ryno.classrecorder.ui.screens

import com.ryno.classrecorder.core.CourseSlot
import com.ryno.classrecorder.core.RecordingRecord
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScheduleTimelineTest {
    @Test fun timelineUsesOnlyLatestCompletedClipFromThisLocalDayAndPeriod() {
        val t = Instant.parse("2026-12-28T16:05:00Z").epochSecond // Dec 29 in Taipei
        fun rec(id: String, whenAt: Long, slot: String = "3", status: String = "completed") =
            RecordingRecord(id, "", "民法", "", "", slot, whenAt, 0L, status, "", emptyList())
        val clips = listOf(
            rec("old", t), rec("yesterday", t - 3600), rec("live", t + 100, status = "recording"),
            rec("latest", (t + 1) * 1000), rec("otherPeriod", t, slot = "4"), rec("untagged", t, slot = "")
        )
        val result = scheduleRecordingsOn(clips, LocalDate.parse("2026-12-29"), ZoneId.of("Asia/Taipei"))
        assertEquals("latest", result["民法" to "3"]?.id)
        assertEquals("otherPeriod", result["民法" to "4"]?.id)
        assertEquals(2, result.size)
    }

    @Test fun timeRailHandlesNonstandardAndMissingHoursWithoutCrashing() {
        assertEquals(485, scheduleMinutes("8:05"))
        assertEquals(0, scheduleMinutes("00:00"))
        assertNull(scheduleMinutes(""))
        assertNull(scheduleMinutes("25:00"))
        assertNull(scheduleMinutes("10:61"))
    }

    @Test fun dayProgressFindsNearestClassRatherThanFirstImportedRow() {
        val p = scheduleDayProgress(listOf("15:20–16:10", "13:25–14:15", "14:20–15:10"), 11 * 60 + 50)!!
        assertEquals(1, p.nextIndex)
        assertEquals(95, p.minutesUntilNext)
        assertEquals(0, p.completed)
        assertEquals(970, p.lastEnd)
        assertEquals(false, p.inClass)
    }

    @Test fun dayProgressHandlesBreaksCurrentAndFinishedClasses() {
        val schedule = listOf("08:10–09:00", "09:05–09:55")
        assertEquals(true, scheduleDayProgress(schedule, 490)?.inClass)
        val breakTime = scheduleDayProgress(schedule, 540)!!
        assertEquals(false, breakTime.inClass)
        assertEquals(1, breakTime.completed)
        assertEquals(5, breakTime.minutesUntilNext)
        val done = scheduleDayProgress(schedule, 595)!!
        assertEquals(2, done.completed)
        assertNull(done.nextIndex)
        assertNull(done.minutesUntilNext)
    }

    @Test fun invalidTimetableDoesNotClaimThatStudentIsFree() {
        assertNull(scheduleDayProgress(listOf("08:00–09:00", "Unknown"), 600))
        assertNull(scheduleDayProgress(listOf("10:00–09:00"), 600))
        assertNull(scheduleDayProgress(emptyList(), 600))
        assertEquals("1h 35m", scheduleCountdown(95))
        assertEquals("1h", scheduleCountdown(60))
        assertEquals("5m", scheduleCountdown(5))
    }

    @Test fun repeatedPeriodLabelsResolveToTheExactCourseSelected() {
        val a = CourseSlot("Design", "Demo", "101")
        val b = CourseSlot("Biology", "Demo", "202")
        val keys = listOf(
            schedulePeriodKey("A", "09:00–10:00", a),
            schedulePeriodKey("A", "10:00–11:00", b),
            schedulePeriodKey("A", "10:00–11:00", a),
            schedulePeriodKey("A", "09:00–10:00", a.copy(room = "102"))
        )
        assertEquals(4, keys.distinct().size)
        assertEquals(1, keys.indexOf(schedulePeriodKey("A", "10:00–11:00", b)))
        // Field boundaries must not collapse when an imported name includes punctuation.
        assertEquals(false, schedulePeriodKey("A:B","C",a) == schedulePeriodKey("A","B:C",a))
    }

    @Test fun draggingMapsToLogicalCellsAndClampsAtTheEdges() {
        assertEquals(0f, scheduleDragIndex(-5f, 350f, false), .001f)
        assertEquals(6f, scheduleDragIndex(999f, 350f, false), .001f)
        assertEquals(2.5f, scheduleDragIndex(150f, 350f, false), .001f)
        assertEquals(0f, scheduleDragIndex(325f, 350f, true), .001f)
        assertEquals(6f, scheduleDragIndex(25f, 350f, true), .001f)
        assertEquals(0f, scheduleDragIndex(5f, 0f, false), .001f)
    }

    @Test fun monogramsDoNotSplitCjkSupplementaryCharacters() {
        assertEquals("𠮷", scheduleInitial(" 𠮷田"))
        assertEquals("民", scheduleInitial("民法"))
        assertEquals("C", scheduleInitial("calculus"))
        assertEquals("·", scheduleInitial(" "))
    }
}
