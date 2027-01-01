package com.ryno.classrecorder.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Test

class FilenameDragSlotsTest {
    private val slots = FilenameDragSlots.tops(
        listOf("class", "date", "time", "room"),
        mapOf("class" to 54, "date" to 98, "time" to 63, "room" to 54), 1
    )

    @Test fun measuredHeightsIncludeDividersAndKeepWrappedLabelsInTheirOwnSlot() {
        assertEquals(listOf(0, 55, 154, 218, 273), slots)
        assertEquals(1, FilenameDragSlots.destination(slots, 4, 0, 100f))
        assertEquals(2, FilenameDragSlots.destination(slots, 4, 0, 106f))
    }

    @Test fun heldPartCannotCrossIntoDisabledRows() {
        val travel = FilenameDragSlots.move(slots, 2, 0, 0f, 10000f)
        assertEquals(55f, travel, 0f)
        assertEquals(1, FilenameDragSlots.destination(slots, 2, 0, travel))
        assertEquals(-55f, FilenameDragSlots.move(slots, 2, 1, 0f, -10000f), 0f)
    }

    @Test fun geometryChangesAndBadSamplesCannotCommitAnInvalidDrop() {
        assertEquals(0f, FilenameDragSlots.move(emptyList(), 3, 2, 50f, 1f), 0f)
        assertEquals(0f, FilenameDragSlots.move(slots, 2, 2, 50f, 1f), 0f)
        assertEquals(12f, FilenameDragSlots.move(slots, 3, 0, 12f, Float.NaN), 0f)
        assertEquals(1, FilenameDragSlots.destination(slots, 3, 1, Float.NaN))
    }
}
