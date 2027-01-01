package com.ryno.classrecorder.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Test

class MicrophonePickerContextTest {
    @Test fun idleSheetDoesNotShowStaleCaptureRoute() {
        assertEquals("Microphone" to null, microphonePickerContext(false, "Old USB mic"))
    }

    @Test fun activeOrPausedTakeIdentifiesRealInputAndNextTakeScope() {
        assertEquals("Mic for next recording" to "This recording keeps using USB headset.",
            microphonePickerContext(true, "  USB headset  "))
    }

    @Test fun unknownActualRouteDoesNotImplySavedChoiceIsLive() {
        for (label in listOf(null, "", "   ")) {
            assertEquals("Mic for next recording" to "The microphone for this recording won't change.",
                microphonePickerContext(true, label))
        }
    }
}
