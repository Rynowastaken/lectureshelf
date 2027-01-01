package com.ryno.classrecorder.ui.components

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfirmActionsLayoutTest {
    @Test fun actionsRemainSideBySideWhenBothLabelsFit() {
        assertTrue(confirmActionsFitInRow(300f, 10f, 145f, 90f))
        assertTrue(confirmActionsFitInRow(300f, 10f, 80f, 145f))
    }

    @Test fun actionsStackWhenEitherLabelWouldBeTruncated() {
        assertFalse(confirmActionsFitInRow(300f, 10f, 146f, 90f))
        assertFalse(confirmActionsFitInRow(300f, 10f, 90f, 146f))
        assertFalse(confirmActionsFitInRow(120f, 10f, 100f, 100f))
    }
}
