package com.ryno.classrecorder.ui.screens

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ManualClassChangeTest {
    private val valid = ManualClassChange(day = 0, start = "09:00", end = "10:00", name = "Accounting")

    @Test fun acceptsNormalAndWeekendClasses() {
        assertNull(valid.validationError())
        assertNull(valid.copy(day = 6, start = "8:30", end = "11:30", name = "會計學").validationError())
    }

    @Test fun rejectsInvalidTimeOrDay() {
        for (draft in listOf(valid.copy(day = 7), valid.copy(day = -1), valid.copy(start = "9:0"),
            valid.copy(start = "24:00"), valid.copy(start = "+9:00"), valid.copy(end = "09:00"),
            valid.copy(end = "08:30"), valid.copy(end = "10:60"))) {
            assertNotNull(draft.validationError())
        }
    }

    @Test fun requiresAHealthyCourseNameAndStableDeleteKey() {
        assertNotNull(valid.copy(name = " ").validationError())
        assertNotNull(valid.copy(teacher = "x".repeat(257)).validationError())
        assertNotNull(valid.copy(name = "A\nB").validationError())
        assertNull(ManualClassChange(slot = "manual-123", delete = true).validationError())
        assertNotNull(ManualClassChange(delete = true).validationError())
    }
}
