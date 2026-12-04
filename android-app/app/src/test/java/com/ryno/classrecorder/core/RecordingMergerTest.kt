package com.ryno.classrecorder.core

import org.junit.Assert.assertEquals
import org.junit.Test

class RecordingMergerTest {
    private fun rec(
        id: String,
        startedAt: Long,
        notes: String = "",
        tags: List<String> = emptyList()
    ) = RecordingRecord(
        id = id,
        filePath = "/tmp/$id.m4a",
        courseName = "Economics",
        teacher = "",
        room = "3701",
        slot = "4",
        startedAt = startedAt,
        durationMs = 5_000L,
        status = "completed",
        notes = notes,
        tags = tags
    )

    @Test
    fun defaultOrderSortsChronologicallyOldestFirst() {
        val second = rec("b", startedAt = 200L)
        val first = rec("a", startedAt = 100L)
        assertEquals(listOf("a", "b"), RecordingMerger.defaultOrder(listOf(second, first)).map { it.id })
    }

    @Test
    fun mergeNotesAndTagsCombinesCleanlyWithoutDuplicates() {
        val a = rec("a", 100L, notes = "Part 1 intro", tags = listOf("midterm", " ch1 "))
        val b = rec("b", 200L, notes = "", tags = listOf("ch1", "summary", ""))
        val c = rec("c", 300L, notes = "Part 2 recap", tags = listOf("midterm"))

        assertEquals("Part 1 intro\n\nPart 2 recap", RecordingMerger.mergeNotes(listOf(a, b, c)))
        assertEquals(listOf("midterm", "ch1", "summary"), RecordingMerger.mergeTags(listOf(a, b, c)))
    }
}
