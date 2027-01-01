package com.ryno.classrecorder.ui.screens

import com.ryno.classrecorder.core.RecordingRecord
import com.ryno.classrecorder.service.RecorderState
import org.junit.Assert.*
import org.junit.Test

class InlineCaptureStripTest {
    private fun running(id: String = "one", paused: Boolean = false, amplitude: Float = 0f) =
        RecorderState(isRecording = true, isPaused = paused, amplitude = amplitude,
            activeRecording = RecordingRecord(id, "/tmp/synthetic-test.m4a", "Test",
                "", "", "", 0, 0, "recording", "", emptyList()))

    @Test fun staleCallbacksCannotOwnANewSessionOrAnIdleRecorder() {
        assertTrue(ownsCaptureSession(running(), "one"))
        assertTrue(ownsCaptureSession(running(paused = true), "one"))
        assertFalse(ownsCaptureSession(running("two"), "one"))
        assertFalse(ownsCaptureSession(running().copy(isRecording = false), "one"))
        assertFalse(ownsCaptureSession(running().copy(activeRecording = null), "one"))
    }

    @Test fun oneSampleRingAcceptsOnlyThisRunningUnpausedSession() {
        val ring = CaptureSamples()
        ring.accept(running(amplitude = .25f), "one")
        ring.accept(running(id = "two", amplitude = 1f), "one")
        ring.accept(running(paused = true, amplitude = 1f), "one")
        ring.accept(running(amplitude = 1f).copy(isRecording = false), "one")
        assertEquals(1, ring.count)
        assertEquals(0f, ring.visibleSample(0, 2), 0f)
        assertEquals(.25f, ring.visibleSample(1, 2), 0f)
        ring.accept(running(amplitude = .8f), "one")
        assertEquals(.25f, ring.visibleSample(0, 2), 0f)
        assertEquals(.8f, ring.visibleSample(1, 2), 0f)
    }

    @Test fun silenceAndInvalidAmplitudeNeverDrawSignal() {
        val ring = CaptureSamples()
        for (amplitude in listOf(0f, Float.NaN, Float.POSITIVE_INFINITY, -2f)) {
            ring.accept(running(amplitude = amplitude), "one")
        }
        assertEquals(listOf(0f, 0f, 0f, 1f), (0..3).map { ring.visibleSample(it, 4) })
    }

    @Test fun originalUpwardRevealAndDownwardFoldRequireDirectionAndDistance() {
        assertNull(captureSwipeExpands(false, 32f, 28f))
        assertNull(captureSwipeExpands(false, -12f, 28f))
        assertEquals(true, captureSwipeExpands(false, -28f, 28f))
        assertNull(captureSwipeExpands(true, -32f, 28f))
        assertEquals(false, captureSwipeExpands(true, 32f, 28f))
        assertNull(captureSwipeExpands(true, 10f, 28f))
    }

    @Test fun marksKeepStableKeysWhenANewTimestampIsPrependedOrACaptionChanges() {
        val old = captureTimestampRows(listOf(2000L to "", 1000L to "earlier"))
        val added = captureTimestampRows(listOf(3000L to "", 2000L to "edited", 1000L to "earlier"))
        assertEquals(old.map { it.key }, added.drop(1).map { it.key })
        val sameTime = captureTimestampRows(listOf(2000L to "", 2000L to "edited", 1000L to "earlier"))
        assertEquals(3, sameTime.map { it.key }.toSet().size)
        assertEquals(old.map { it.key }, sameTime.drop(1).map { it.key })
    }

    @Test fun noteComposerOnlyTargetsAnExistingUnsavedTimestamp() {
        val marks = listOf(1000L to "", 2000L to "saved", 3000L to "", 3000L to "saved second mark")
        assertTrue(captureNoteEditable(marks, 1000L, false))
        assertTrue(captureNoteEditable(marks, 3000L, false))
        assertFalse(captureNoteEditable(marks, 1000L, true))
        assertFalse(captureNoteEditable(marks, 2000L, false))
        assertFalse(captureNoteEditable(marks, 4000L, false))
        assertFalse(captureNoteEditable(emptyList(), 0L, false))
    }

    @Test fun editorLayoutKeepsUsableSpaceAfterTallKeyboardAndLargeText() {
        assertEquals(CaptureComposerLayout(false, true, false, false), captureComposerLayout(300f, 330f, 1f))
        assertEquals(CaptureComposerLayout(true, true, false, false), captureComposerLayout(230f, 292f, 1.4f))
        assertEquals(CaptureComposerLayout(true, false, false, true), captureComposerLayout(100f, 292f, 1.4f))
        assertEquals(CaptureComposerLayout(true, false, true, false), captureComposerLayout(100f, 600f, 1f))
    }

    @Test fun fullscreenAndCompactWaveformsSeeTheSameLatestSamplesAfterWrap() {
        val ring = CaptureSamples()
        repeat(80) { ring.accept(running(amplitude = it / 80f), "one") }
        assertEquals(64, ring.count)
        assertEquals(16f / 80, ring.visibleSample(0, 64), 0f)
        assertEquals(76f / 80, ring.visibleSample(0, 4), 0f)
        assertEquals(ring.visibleSample(63, 64), ring.visibleSample(3, 4), 0f)
        assertEquals(79f / 80, ring.visibleSample(63, 64), 0f)
    }
}
