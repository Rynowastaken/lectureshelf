package com.ryno.classrecorder.ui

import org.junit.Assert.*
import org.junit.Test

class PhotoPaletteTest {
    @Test fun warmPhotoStaysWarmEvenWithNeutralBackground() {
        val pixels = IntArray(64) { if (it < 36) 0xffe89a58.toInt() else 0xffefefef.toInt() }
        val p = PhotoPalette.seed(pixels)
        assertTrue((p ushr 16 and 255) > (p ushr 8 and 255))
        assertTrue((p ushr 8 and 255) > (p and 255))
    }

    @Test fun grayAndAlmostGrayDoNotGainAHue() {
        val pixels = IntArray(256) { 0xff000000.toInt() or (it shl 16) or ((it - 2).coerceAtLeast(0) shl 8) or it }
        val p = PhotoPalette.seed(pixels)
        assertEquals(p ushr 16 and 255, p ushr 8 and 255)
        assertEquals(p ushr 8 and 255, p and 255)
    }

    @Test fun tinyTintOrTransparentPixelsCannotTurnAGrayImageBlue() {
        val pixels = IntArray(100) { when {
            it < 4 -> 0xff1940cd.toInt()
            it < 48 -> 0x003679ff
            else -> 0xffa0a0a0.toInt()
        } }
        val p = PhotoPalette.seed(pixels)
        assertEquals(p ushr 16 and 255, p and 255)
        assertEquals(0xff707070.toInt(), PhotoPalette.seed(intArrayOf()))
    }

    @Test fun dominantHueWinsWithoutBlendingComplementIntoMud() {
        val votes = IntArray(100) { if (it < 80) 0xff1e94d9.toInt() else 0xffff7714.toInt() }
        assertEquals(0xff1e94d9.toInt(), PhotoPalette.seed(votes))
    }
}
