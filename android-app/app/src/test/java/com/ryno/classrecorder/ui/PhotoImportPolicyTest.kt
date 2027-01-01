package com.ryno.classrecorder.ui

import java.io.ByteArrayOutputStream
import java.io.InputStream
import org.junit.Assert.*
import org.junit.Test

class PhotoImportPolicyTest {
    @Test fun validatesDimensionsBeforeAllocatingPixelStorage() {
        assertNull(PhotoImportPolicy.sampleSize(-1, 320, 1440))
        assertNull(PhotoImportPolicy.sampleSize(Int.MAX_VALUE, Int.MAX_VALUE, 1440))
        assertNull(PhotoImportPolicy.sampleSize(20_000, 20_000, 1440))
        assertNotNull(PhotoImportPolicy.sampleSize(16_320, 12_240, 1440))
        assertEquals(4, PhotoImportPolicy.sampleSize(2881, 1440, 1440))
        assertEquals(1, PhotoImportPolicy.sampleSize(1, 1, 1440))
    }
    @Test fun readsExactlyAtLimitAndRejectsEmptyOrOverBudgetContent() {
        val payload = ByteArray(31) { it.toByte() }
        val out = ByteArrayOutputStream()
        assertTrue(PhotoImportPolicy.copyBounded(payload.inputStream(), out, 31))
        assertArrayEquals(payload, out.toByteArray())
        assertFalse(PhotoImportPolicy.copyBounded(payload.inputStream(), ByteArrayOutputStream(), 30))
        assertFalse(PhotoImportPolicy.copyBounded(byteArrayOf().inputStream(), ByteArrayOutputStream(), 31))
    }
    @Test fun rejectsNoProgressProviderRatherThanLooping() {
        var reads = 0
        val stuck = object : InputStream() {
            override fun read(): Int = error("not used")
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                check(++reads == 1)
                return 0
            }
        }
        assertFalse(PhotoImportPolicy.copyBounded(stuck, ByteArrayOutputStream(), 31))
    }
}
