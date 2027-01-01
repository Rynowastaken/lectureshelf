package com.ryno.classrecorder.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Test

class WeekdayRowsTest {
    @Test fun wholeWeekFitsAtMinimumTouchWidth() {
        assertEquals(listOf(0..6), weekdayRows(336f, 1f))
        assertEquals(listOf(0..3, 4..6), weekdayRows(335f, 1f))
    }

    @Test fun largerTypeBreaksIntoBalancedRowsWithoutDroppingOrReorderingDays() {
        val rows = weekdayRows(336f, 1.5f)
        assertEquals(listOf(4, 3), rows.map { it.count() })
        assertEquals((0..6).toList(), rows.flatten())
        assertEquals(listOf(0..6), weekdayRows(560f, 1.5f))
    }

    @Test fun veryNarrowLargeTextUsesThreeBalancedRows() {
        val rows = weekdayRows(260f, 1.8f)
        assertEquals(listOf(3, 2, 2), rows.map { it.count() })
        assertEquals((0..6).toList(), rows.flatten())
    }

    @Test fun paletteMeasuresCellsBeforeBalancingRows() {
        assertEquals(6, swatchColumns(348f, 56f, 6))
        assertEquals(3, swatchColumns(300f, 56f, 6))
        assertEquals(2, swatchColumns(150f, 60f, 6))
        assertEquals(1, swatchColumns(60f, 100f, 6))
    }
}
