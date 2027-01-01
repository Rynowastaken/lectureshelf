package com.ryno.classrecorder.ui

import com.ryno.classrecorder.core.RecordingRecord
import org.junit.Assert.*
import org.junit.Test

class RecordingExportSelectionTest {
    private fun lecture(id: String, course: String = "A", status: String = "completed") =
        RecordingRecord(id, "/synthetic/$id.m4a", course, "", "", "", 1, 2, status, "", emptyList())

    @Test fun restoresExactlyOneSelectedRecordingAfterProcessDeath() {
        val a = lecture("first"); val b = lecture("second")
        val request = RecordingExportSelection.prepare(ExportTarget.Selected(setOf(b.id)), ExportFormat.SINGLE_AUDIO, listOf(a,b))!!
        val restored = RecordingExportSelection.decode(request.encode())!!
        assertEquals(ExportFormat.SINGLE_AUDIO, restored.format)
        assertEquals(listOf(b), restored.resolve(listOf(a, b, lecture("new"))))
    }

    @Test fun invalidExpiredOrMissingRequestsNeverExpandIntoAll() {
        listOf(null, emptyList(), listOf("ZIP"), listOf("OTHER","a"), listOf("SINGLE_AUDIO","a","b"),
            listOf("ZIP", ""), listOf("ZIP", "a", "a")).forEach { assertNull(RecordingExportSelection.decode(it)) }
        val one = RecordingExportSelection.decode(listOf("SINGLE_AUDIO", "removed"))!!
        assertNull(one.resolve(listOf(lecture("other"))))
    }

    @Test fun laterRecordingsAndIncompletesNeverEnterAnOpenExport() {
        val a = lecture("1"); val b = lecture("2", "B"); val active = lecture("active", status = "recording")
        val source = listOf(a, b, active)
        val all = RecordingExportSelection.prepare(ExportTarget.All, ExportFormat.ZIP, source)!!
        assertEquals(setOf(a.id,b.id), all.ids)
        assertEquals(listOf(a,b), all.resolve(source + lecture("created later")))
        val course = RecordingExportSelection.prepare(ExportTarget.Course("A"), ExportFormat.ZIP, source)!!
        assertEquals(listOf(a), course.resolve(source + lecture("same course later")))
        assertNull(all.resolve(listOf(a,active)))
        assertNull(all.resolve(listOf(a,b.copy(status="recording"))))
        assertNull(RecordingExportSelection.prepare(ExportTarget.Selected(setOf("active")), ExportFormat.SINGLE_AUDIO, source))
    }
}
