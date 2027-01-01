package com.ryno.classrecorder.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class MistTrackTest {
    @Test fun grabbingCurrentSlotPreservesItsCenterAndOtherSlotsFollowTheFinger() {
        assertEquals(0f, MistTrack.start(82f, 308f, 4f, 100f, 0, 2, false), 0f)
        assertEquals(2f, MistTrack.start(254f, 308f, 4f, 100f, 0, 2, false), 0f)
        assertEquals(2f, MistTrack.start(54f, 308f, 4f, 100f, 0, 2, true), 0f)
    }

    @Test fun clampedMovementAndRtlAreSymmetric() {
        assertEquals(1f, MistTrack.move(.5f, 50f, 100f, 2, false), 0f)
        assertEquals(0f, MistTrack.move(.5f, 100f, 100f, 2, true), 0f)
        assertEquals(2f, MistTrack.move(.5f, 1000f, 100f, 2, false), 0f)
    }

    @Test fun aFlickAndAStationaryReleaseAreDifferent() {
        assertEquals(1, MistTrack.release(.46f, 500f, 8, 100f, 3, false))
        assertEquals(0, MistTrack.release(.46f, 500f, 150, 100f, 3, false))
        assertEquals(0, MistTrack.release(.8f, 600f, 8, 100f, 3, true))
        assertEquals(3, MistTrack.release(3f, 9000f, 4, 100f, 3, false))
    }

    @Test fun collapsedTrackKeepsTheCurrentChoiceAndDoesNotThrowOnRelease() {
        for (step in listOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY)) {
            assertEquals(2f, MistTrack.start(10f, 100f, 4f, step, 2, 3, false), 0f)
            assertEquals(2f, MistTrack.move(2f, 50f, step, 3, false), 0f)
            assertEquals(2, MistTrack.release(2f, 1200f, 8, step, 3, true))
        }
    }

    @Test fun invalidMotionIsIgnoredAndNegativeLastIndexIsSafe() {
        for (bad in listOf(Float.NaN, Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY)) {
            assertEquals(2f, MistTrack.start(bad, 100f, 4f, 10f, 2, 3, true), 0f)
            assertEquals(2f, MistTrack.move(2f, bad, 10f, 3, false), 0f)
            assertEquals(1, MistTrack.release(1.1f, bad, 9, 10f, 3, false))
            assertEquals(0, MistTrack.release(bad, 0f, 150, 10f, 3, true))
        }
        assertEquals(0, MistTrack.release(2f, 500f, 1, 10f, -1, false))
    }

    @Test fun extremeFiniteValuesAlwaysProduceAnInRangeSlot() {
        for (rtl in listOf(false, true)) for (v in listOf(-Float.MAX_VALUE, -1f, 0f, 1f, Float.MAX_VALUE)) {
            for (step in listOf(Float.MIN_VALUE, .1f, 200f, Float.MAX_VALUE)) {
                val start = MistTrack.start(v, 100f, 4f, step, 0, 2, rtl)
                val end = MistTrack.move(start, v, step, 2, rtl)
                val result = MistTrack.release(end, v, 8, step, 2, rtl)
                org.junit.Assert.assertTrue(start.isFinite() && start in 0f..2f)
                org.junit.Assert.assertTrue(end.isFinite() && end in 0f..2f)
                org.junit.Assert.assertTrue(result in 0..2)
            }
        }
    }
}
