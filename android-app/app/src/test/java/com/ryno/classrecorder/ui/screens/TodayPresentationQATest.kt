package com.ryno.classrecorder.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TodayPresentationQATest {
    @Test fun agendaOrderIsStableAndInvalidPeriodsStayVisibleAtEnd() {
        val ranges = listOf("15:20–16:10", "08:00–09:00", "08:00–09:15", "06:00–05:00", "Unknown")
        assertEquals(listOf(1, 2, 0, 3, 4), agendaOrder(ranges))
        assertEquals(1, agendaActiveIndex(ranges, 480))
        assertEquals(2, agendaActiveIndex(ranges, 540))
        assertNull(agendaActiveIndex(ranges, 555))
    }

    @Test fun visualSortingDoesNotChangeNativeOverlapTieBreak() {
        val ranges = listOf("09:00–10:00", "08:30–10:05")
        assertEquals(listOf(1, 0), agendaOrder(ranges))
        assertEquals(0, agendaActiveIndex(ranges, 550))
        assertEquals(1, agendaActiveIndex(ranges, 600))
    }

    @Test fun consecutivePeriodsChangeFocusOnTheExactBoundaryWithoutAFalseBreak() {
        val periods = listOf("13:25–14:15", "14:15–15:05", "15:20–16:10")
        val before = scheduleDayProgress(periods, 14 * 60 + 14)!!
        val boundary = scheduleDayProgress(periods, 14 * 60 + 15)!!
        assertTrue(before.inClass)
        assertEquals(0, before.completed)
        assertEquals(1, before.nextIndex)
        assertEquals(1, before.minutesUntilNext)
        assertTrue(boundary.inClass)
        assertEquals(1, boundary.completed)
        assertEquals(2, boundary.nextIndex)
        assertEquals(65, boundary.minutesUntilNext)
    }

    @Test fun equalStartTimesRetainTheNativeFirstSourceRowTieBreak() {
        val periods = listOf("16:00–17:00", "09:00–09:45", "09:00–09:50")
        assertEquals(1, scheduleDayProgress(periods, 8 * 60 + 45)!!.nextIndex)
        val stillInClass = scheduleDayProgress(periods, 9 * 60 + 45)!!
        assertEquals(1, stillInClass.completed)
        assertTrue(stillInClass.inClass)
        assertEquals(0, stillInClass.nextIndex)
    }

    @Test fun overnightAndInvalidDataDoNotProduceFinishedOrFreeLabels() {
        val ranges = listOf("08:10–09:00", "23:50–00:10")
        assertNull(scheduleDayProgress(ranges, 23 * 60 + 55))
        assertNull(scheduleDayProgress(listOf("08:10–09:00"), -1))
        assertNull(scheduleDayProgress(listOf("08:10–09:00"), 1440))
    }

    @Test fun fullDayStateTransitionsUseNormalizedTimesNotImportOrder() {
        val source = listOf("15:20 ～ 16:10", "13:25 ~ 14:15", "14:20 - 15:10")
        val ranges = source.map(UiFormatters::formatTimeRange)
        val starts = listOf(920, 805, 860)
        val ends = listOf(970, 855, 910)
        for (minute in 0 until 1440) {
            val p = scheduleDayProgress(ranges, minute)!!
            val ordered = listOf(1, 2, 0)
            val next = ordered.firstOrNull { starts[it] > minute }
            val expectedActive = ordered.any { minute >= starts[it] && minute < ends[it] }
            assertEquals("minute $minute", expectedActive, p.inClass)
            assertEquals("minute $minute", ends.count { it <= minute }, p.completed)
            assertEquals("minute $minute", next, p.nextIndex)
            assertEquals("minute $minute", next?.let { starts[it] - minute }, p.minutesUntilNext)
        }
        assertFalse(scheduleDayProgress(ranges, 970)!!.inClass)
    }
}
