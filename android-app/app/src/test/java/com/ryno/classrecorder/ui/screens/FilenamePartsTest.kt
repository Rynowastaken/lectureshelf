package com.ryno.classrecorder.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Test

class FilenamePartsTest {
    @Test fun displayOrderReflectsExistingTemplateAndIgnoresUnknownParts() {
        assertEquals(listOf("time", "date"), FilenameParts.included("{time}_{unrecognized}_{date}_{time}"))
    }

    @Test fun reorderPreservesLiteralsSeparatorsAndUnknownTokens() {
        val pattern = "Lecture-{class} / {custom}-{date} at {time}"
        assertEquals("Lecture-{date} / {custom}-{time} at {class}", FilenameParts.move(pattern, "class", 20))
        assertEquals(pattern, FilenameParts.move(pattern, "class", -20))
        assertEquals(pattern, FilenameParts.move(pattern, "room", -1))
    }

    @Test fun removingATokenAlsoRemovesOneAutoSeparator() {
        val pattern = "{class}_{date}_{room}"
        assertEquals("{date}_{room}", FilenameParts.toggle(pattern, "class"))
        assertEquals("{class}_{room}", FilenameParts.toggle(pattern, "date"))
        assertEquals("{class}_{date}", FilenameParts.toggle(pattern, "room"))
    }

    @Test fun togglingAddsOrRemovesOnlyTheNamedField() {
        assertEquals("{class}", FilenameParts.toggle("", "class"))
        assertEquals("{class}_{date}", FilenameParts.toggle("{class}", "date"))
        assertEquals("lecture", FilenameParts.toggle("lecture_{date}_{date}", "date"))
        assertEquals("", FilenameParts.toggle("{class}", "class"))
    }

    @Test fun movingARepeatedFieldRetainsItsMultiplicity() {
        assertEquals("{time}/{date}/{date}", FilenameParts.move("{date}/{time}/{date}", "time", -1))
    }
}
