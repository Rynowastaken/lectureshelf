package com.ryno.classrecorder.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class UniGentReviewEditsTest {
    private fun course(id: Int, start: String, end: String, day: Int = 0) =
        ScreenshotReviewRow(
            id = id,
            change = ManualClassChange(day = day, name = "資料結構", start = start, end = end),
            recognizedText = "資料結構  A201",
            note = "Check the start time.",
        )

    @Test fun editingASelectedClassComparesByIdentityNotByCourseNameOrOldSlot() {
        val morning = course(21, "08:00", "09:00").copy(selected = true)
        val later = course(42, "09:00", "10:00").copy(selected = true)
        val selected = listOf(morning, later)

        val overlap = morning.copy(change = morning.change.copy(end = "09:05"))
        assertNotNull(screenshotReviewError(overlap, selected))
        assertNull(screenshotReviewError(overlap, listOf(morning)))

        val moved = overlap.copy(change = overlap.change.copy(day = 1))
        assertNull(screenshotReviewError(moved, selected))
        // A draft edit must not mutate the original selected row.
        assertEquals("09:00", morning.change.end)
    }

    @Test fun bulkSelectionKeepsStableIdsAndSourceDetailsIncludingRejectedRows() {
        val first = course(42, "09:00", "10:00")
        val overlapping = course(3, "09:45", "11:00").copy(selected = true)
        val next = course(10, "10:00", "10:30")
        val input = listOf(first, overlapping, next)
        val selected = selectValidScreenshotRows(input)

        assertEquals(listOf(true, false, true), selected.map { it.selected })
        assertEquals(input, selected.zip(input).map { (updated, before) ->
            updated.copy(selected = before.selected)
        })
        assertEquals(selected, selectValidScreenshotRows(selected))
    }

    @Test fun correctingAnIncompleteOrWeekdaylessRowMakesItSelectable() {
        val malformed = course(12, "12:00", "11:50", day = -1)
        val badTime = malformed.copy(change = malformed.change.copy(day = 4))
        val fixed = badTime.copy(change = badTime.change.copy(end = "12:50"))

        assertNotNull(screenshotReviewError(malformed, emptyList()))
        assertNotNull(screenshotReviewError(badTime, emptyList()))
        assertNull(screenshotReviewError(fixed, emptyList()))
        assertEquals(listOf(fixed.copy(selected = true)), selectValidScreenshotRows(listOf(fixed)))
    }

    @Test fun firstLookNeverSilentlyPicksAWinnerOfAnOcrOverlap() {
        val ordinary = "Times are estimates. Check start and end times."
        val a = course(17, "08:00", "09:00").copy(note = ordinary)
        val b = course(2, "08:50", "09:40").copy(note =
            "Start time estimated; the first hour label was unclear. Check both times.")
        val adjacent = course(3, "09:40", "10:00").copy(note = ordinary)
        val differentDay = course(4, "08:00", "09:00", day = 1).copy(note = ordinary)
        val order = listOf(b, differentDay, adjacent, a)
        val reviewed = initialScreenshotSelection(order)

        assertEquals(order.map { it.id }, reviewed.map { it.id })
        assertEquals(setOf(3, 4), reviewed.filter { it.selected }.map { it.id }.toSet())
        assertEquals(setOf(3, 4),
            initialScreenshotSelection(order.reversed()).filter { it.selected }.map { it.id }.toSet())
    }

    @Test fun firstLookSeparatesIncompleteTimeOrTitleFromMissingOptionalDetails() {
        val optional = course(8, "11:00", "12:00").copy(note =
            "Times are estimates. Check start and end times. Couldn't find the room. Check the details.")
        val clipped = course(9, "13:00", "14:00").copy(note = "Class may be cut off. Check start and end times.")
        val inferred = course(11, "08:00", "09:00").copy(note =
            "Start time estimated; the first hour label was unclear. Check both times.")
        val noTitle = course(5, "15:00", "16:00").let { it.copy(change = it.change.copy(name = "")) }
        val firstLook = initialScreenshotSelection(listOf(optional, clipped, inferred, noTitle))
        assertEquals(listOf(true, false, false, false), firstLook.map { it.selected })
        assertEquals(emptyList<ScreenshotReviewRow>(), initialScreenshotSelection(emptyList()))
    }

    @Test fun clippedCourseTitleOverridesOtherwiseNonblockingOcrNotes() {
        val common = "Times are estimates. Check start and end times."
        val optional = "Check room, instructor and estimated times."
        val clipped = "Course title is cut off in the image."
        val rows = listOf(
            course(1, "08:00", "09:00").copy(note = "$common $clipped"),
            course(2, "09:00", "10:00").copy(note = "$optional $clipped"),
            course(3, "10:00", "11:00").copy(note = "$common Couldn't find the room. Check the details."),
            course(4, "11:00", "12:00").copy(note = optional),
        )

        assertEquals(listOf(false, false, true, true),
            initialScreenshotSelection(rows).map { it.selected })
        // A student may still explicitly accept a short or deliberately truncated title.
        assertNull(screenshotReviewError(rows.first(), emptyList()))
    }
}
