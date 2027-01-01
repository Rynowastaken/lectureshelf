package com.ryno.classrecorder.ui

import java.io.InputStream
import java.io.OutputStream

/** Never give a full decoder an invalid or impractically large photo header. */
internal object PhotoImportPolicy {
    const val MAX_SOURCE_BYTES = 25L * 1024 * 1024
    // Allows current 200 MP camera photos while rejecting dimensions far beyond display use.
    private const val MAX_PIXELS = 256_000_000L
    private const val MAX_AXIS = 65_535

    fun sampleSize(width: Int, height: Int, edge: Int): Int? {
        if (width !in 1..MAX_AXIS || height !in 1..MAX_AXIS || edge <= 0 ||
            width.toLong() * height > MAX_PIXELS) return null
        var sample = 1
        while (maxOf(width, height).toLong() > edge.toLong() * sample) sample *= 2
        return sample
    }

    /** Leaves discarding the staged file to the caller; a broken provider returning 0 must not spin. */
    fun copyBounded(input: InputStream, output: OutputStream, limit: Long = MAX_SOURCE_BYTES): Boolean {
        val buffer = ByteArray(16 * 1024)
        var bytes = 0L
        while (true) {
            val n = input.read(buffer)
            if (n < 0) return bytes > 0
            if (n == 0 || bytes + n > limit) return false
            output.write(buffer, 0, n)
            bytes += n
        }
    }
}
