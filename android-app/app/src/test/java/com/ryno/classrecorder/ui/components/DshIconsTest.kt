package com.ryno.classrecorder.ui.components

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.VectorPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DshIconsTest {
    @Test
    fun everyPublicIconParsesAndStaysCached() {
        val getters = DshIcons::class.java.methods.filter {
            it.parameterCount == 0 && it.returnType == ImageVector::class.java
        }
        assertTrue(getters.size >= 50)
        for (get in getters) {
            val vector = get.invoke(DshIcons) as ImageVector
            assertTrue("Empty vector ${get.name}", vector.root.size > 0)
            assertEquals(24f, vector.viewportWidth, 0f)
            assertSame(vector, get.invoke(DshIcons))
        }
    }

    @Test
    fun coverGlyphsHaveAnActualSecondInkPlaneAndMirrorNavigation() {
        for (vec in listOf(DshIcons.Calendar, DshIcons.Recordings, DshIcons.Mic, DshIcons.Bookmark,
                           DshIcons.Folder, DshIcons.Settings, DshIcons.SkipBack, DshIcons.SkipForward)) {
            val paths = (0 until vec.root.size).map { vec.root[it] as VectorPath }
            assertTrue("Missing secondary ink: ${vec.name}", paths.any { it.fillAlpha in 0.1f..0.8f })
            assertTrue(paths.any { it.fillAlpha == 1f })
        }
        assertTrue(DshIcons.ArrowBack.autoMirror)
        assertSame(DshIcons.Calendar, DshIcons.Today)
    }
}
