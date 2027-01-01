package com.ryno.classrecorder.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RecordingFailsafeTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun checkpointRoundTripAndClearRespectsExpectedId() {
        val dir = tempFolder.newFolder("files")
        RecordingFailsafe.saveCheckpoint(dir, "rec-1", "/tmp/a.m4a", 12_345L)
        val loaded = RecordingFailsafe.loadCheckpoint(dir)!!
        assertEquals("rec-1", loaded.id)
        assertEquals("/tmp/a.m4a", loaded.filePath)
        assertEquals(12_345L, loaded.elapsedMs)

        // Clearing with a mismatched ID must leave the newer checkpoint intact
        RecordingFailsafe.clearCheckpoint(dir, expectedId = "rec-other")
        assertEquals("rec-1", RecordingFailsafe.loadCheckpoint(dir)?.id)

        RecordingFailsafe.clearCheckpoint(dir, expectedId = "rec-1")
        assertNull(RecordingFailsafe.loadCheckpoint(dir))
    }

    @Test
    fun resolveRecoveredDurationPrefersProbedThenCheckpointThenFileMtime() {
        val file = tempFolder.newFile("rec.m4a")
        file.writeBytes(byteArrayOf(1, 2, 3, 4))
        val startedAtSec = (file.lastModified() / 1000L) - 42L

        assertEquals(
            18_500L,
            RecordingFailsafe.resolveRecoveredDurationMs(file, startedAtSec, 10_000L, 18_500L)
        )
        assertEquals(
            10_000L,
            RecordingFailsafe.resolveRecoveredDurationMs(file, startedAtSec, 10_000L, null)
        )
        val fallback = RecordingFailsafe.resolveRecoveredDurationMs(file, startedAtSec, null, null)
        assertTrue("Expected >= 40s fallback, got $fallback", fallback >= 40_000L)

        // Future/skewed clock still floors at 1000ms
        assertEquals(
            1000L,
            RecordingFailsafe.resolveRecoveredDurationMs(file, (file.lastModified() / 1000L) + 100L, null, null)
        )
    }

    @Test
    fun unavailablePrimaryDoesNotCrashOrLosePendingAudioAndRetriesLater() {
        val files = tempFolder.newFolder("files-storage-loss")
        val unavailable = File(files, "volume").apply { writeText("not a directory") }
        val target = File(unavailable, "lecture.m4a")
        val take = RecordingRecord("A", target.path, "Class", "", "", "", 42L, 0L, "recording", "", emptyList())
        val pending = RecordingFailsafe.fallbackFile(files, take.id).apply {
            parentFile!!.mkdirs()
            writeText("synthetic audio bytes")
        }
        assertNull(RecordingFailsafe.resolveOrRecoverAudioFile(files, take, null))
        assertEquals("synthetic audio bytes", pending.readText())
        unavailable.delete()
        unavailable.mkdir()
        assertEquals(target, RecordingFailsafe.resolveOrRecoverAudioFile(files, take, null))
        assertEquals("synthetic audio bytes", target.readText())
        assertFalse(pending.exists())
    }

    @Test
    fun fallbacksDoNotCollideAndSupersedeHeadersLeftByFailedEncoders() {
        val files = tempFolder.newFolder("files-fallbacks")
        val takeA = RecordingRecord("A", File(files, "A/lecture.m4a").path, "A", "", "", "", 0, 0, "recording", "", emptyList())
        val takeB = takeA.copy(id = "B", filePath = File(files, "B/lecture.m4a").path)
        val sourceA = RecordingFailsafe.fallbackFile(files, takeA.id)
        val sourceB = RecordingFailsafe.fallbackFile(files, takeB.id)
        assertNotEquals(sourceA, sourceB)
        sourceA.parentFile!!.mkdirs()
        sourceA.writeText("take A")
        sourceB.writeText("take B")
        File(takeA.filePath).apply { parentFile!!.mkdirs(); writeText("header only") }
        assertEquals("take A", RecordingFailsafe.resolveOrRecoverAudioFile(files, takeA, null)?.readText())
        assertEquals("take B", sourceB.readText())
        assertEquals("take B", RecordingFailsafe.resolveOrRecoverAudioFile(files, takeB, null)?.readText())
    }

    @Test
    fun endingPreviousTakeDoesNotReleaseNewTakesLease() {
        val take = RecordingRecord("lease-A", "/unused", "", "", "", "", 0, 0, "recording", "", emptyList())
        val other = take.copy(id = "lease-B")
        try {
            CaptureOwnership.prepare { take }
            CaptureOwnership.prepare { other }
            assertTrue(CaptureOwnership.inUse(take.id))
            CaptureOwnership.release(take.id)
            assertFalse(CaptureOwnership.inUse(take.id))
            assertTrue(CaptureOwnership.inUse(other.id))
        } finally {
            CaptureOwnership.release(take.id)
            CaptureOwnership.release(other.id)
        }
    }

    @Test
    fun savePendingCompletionWritesHashedSidecarWithoutCollisions() {
        val dir = tempFolder.newFolder("files")
        RecordingFailsafe.savePendingCompletion(dir, "rec/123", 99_000L)
        RecordingFailsafe.savePendingCompletion(dir, "rec_123", 45_000L)

        val sidecarA = File(dir, "pending_complete_${RecordingFailsafe.sha256Hex("rec/123")}.properties")
        val sidecarB = File(dir, "pending_complete_${RecordingFailsafe.sha256Hex("rec_123")}.properties")
        assertNotEquals(sidecarA.name, sidecarB.name)
        assertTrue(sidecarA.exists())
        assertTrue(sidecarB.exists())
        assertTrue(sidecarA.readText().contains("rec/123"))
        assertTrue(sidecarA.readText().contains("99000"))
        assertTrue(sidecarB.readText().contains("rec_123"))
        assertTrue(sidecarB.readText().contains("45000"))
    }

    @Test
    fun resolveOrRecoverAudioFileRecoversFromCheckpointAndFallbackDirectory() {
        val filesDir = tempFolder.newFolder("app_files")
        val primaryDir = tempFolder.newFolder("primary")

        // Case 1: recover from checkpoint path
        val primary1 = File(primaryDir, "lecture1.m4a")
        val checkpointFile = File(filesDir, "custom_fallback/lecture1_cp.m4a").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(10, 20, 30, 40))
        }
        val rec1 = RecordingRecord(
            id = "rec-cp",
            filePath = primary1.absolutePath,
            courseName = "Economics",
            teacher = "",
            room = "",
            slot = "",
            startedAt = 1000L,
            durationMs = 0L,
            status = "recording",
            notes = "",
            tags = emptyList()
        )
        val cp = RecordingCheckpoint(id = "rec-cp", filePath = checkpointFile.absolutePath, elapsedMs = 5_000L)
        val recovered1 = RecordingFailsafe.resolveOrRecoverAudioFile(filesDir, rec1, cp)
        assertNotNull(recovered1)
        assertEquals(primary1.absolutePath, recovered1?.absolutePath)
        assertArrayEquals(byteArrayOf(10, 20, 30, 40), primary1.readBytes())
        assertFalse(checkpointFile.exists())

        // Case 2: recover from Recordings/Fallback/<name> without checkpoint
        val primary2 = File(primaryDir, "lecture2.m4a")
        val fallbackFile = File(filesDir, "Recordings/Fallback/lecture2.m4a").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(50, 60, 70))
        }
        val rec2 = rec1.copy(id = "rec-fb", filePath = primary2.absolutePath)
        val recovered2 = RecordingFailsafe.resolveOrRecoverAudioFile(filesDir, rec2, checkpoint = null)
        assertNotNull(recovered2)
        assertEquals(primary2.absolutePath, recovered2?.absolutePath)
        assertArrayEquals(byteArrayOf(50, 60, 70), primary2.readBytes())
        assertFalse(fallbackFile.exists())
    }
}
