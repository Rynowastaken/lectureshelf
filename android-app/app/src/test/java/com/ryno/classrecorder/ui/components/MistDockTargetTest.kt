package com.ryno.classrecorder.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class MistDockTargetTest {
    @Test fun tapSlopDoesNotStealClicksAndVerticalSwipeCancels() {
        assertEquals(DockGesture.Pending, classifyDockGesture(4f, 2f, 8f))
        assertEquals(DockGesture.Cancel, classifyDockGesture(9f, -20f, 8f))
        assertEquals(DockGesture.Horizontal, classifyDockGesture(-20f, 9f, 8f))
    }
    @Test fun slowDragChoosesNearestAnchor() {
        assertEquals(0, dockTarget(.38f, 1f, 4f))
        assertEquals(1, dockTarget(.51f, 0f, 4f))
    }
    @Test fun quickFlickCanCrossBeforeMidpoint() {
        assertEquals(1, dockTarget(.20f, 5f, 4f))
        assertEquals(0, dockTarget(.81f, -5f, 4f))
    }
}
