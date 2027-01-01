package com.ryno.classrecorder.core

import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RecordingMergerTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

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

    @Test
    fun timestampsAreRebasedAccordingToTheRealOrderedAudioLayout() {
        val a = rec("a", 200L, notes = "[00:01] First")
        val b = rec("b", 100L, notes = "Keep this line\n[00:03] Second")
        assertEquals("[00:01] First\n\nKeep this line\n[01:04] Second",
            RecordingMerger.mergeNotes(listOf(a,b), listOf(0L, 61_250L)))
    }

    @Test
    fun failedFinalizationOrNotesNeverEnablesDeletionOfOriginals() {
        for ((audioOk, notesOk) in listOf(false to true, true to false)) {
            var mayDelete = false
            var notesCalled = false
            assertEquals(true, runCatching {
                RecordingMerger.commitBeforeSourceDeletion(complete = { audioOk },
                    persistNotes = { notesCalled = true; notesOk }, onCommitted = { mayDelete = true })
            }.isFailure)
            assertEquals(audioOk, notesCalled)
            assertEquals(false, mayDelete)
        }
        var canDelete = false
        RecordingMerger.commitBeforeSourceDeletion({ true }, { true }, { canDelete = true })
        assertEquals(true, canDelete)
    }

    @Test
    fun mergeM4aFilesRejectsOutputMatchingInputCanonicalPath() {
        val dir = tempFolder.newFolder("audio")
        val sub = File(dir, "nested").apply { mkdirs() }
        val in1 = File(dir, "part1.m4a").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val in2 = File(dir, "part2.m4a").apply { writeBytes(byteArrayOf(4, 5, 6)) }
        val aliasToIn1 = File(sub, "../part1.m4a")

        try {
            RecordingMerger.mergeM4aFiles(listOf(in1, in2), aliasToIn1)
            fail("Expected IllegalArgumentException when output matches an input canonical path")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }
}
