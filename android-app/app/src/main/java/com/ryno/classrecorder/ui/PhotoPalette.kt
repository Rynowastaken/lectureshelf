package com.ryno.classrecorder.ui

import kotlin.math.abs
import kotlin.math.roundToInt

/** Select one representative hue, rather than averaging a multicolored picture into muddy gray.
 * Near-neutral images stay neutral, including a black-and-white image with minor JPEG noise. */
internal object PhotoPalette {
    fun seed(pixels: IntArray): Int {
        val votes = DoubleArray(12)
        val red = DoubleArray(12)
        val green = DoubleArray(12)
        val blue = DoubleArray(12)
        var visible = 0
        var chromatic = 0
        var luminance = 0L
        for (pixel in pixels) {
            if ((pixel ushr 24) < 128) continue
            val r = pixel ushr 16 and 255
            val g = pixel ushr 8 and 255
            val b = pixel and 255
            visible++
            luminance += (54 * r + 183 * g + 19 * b) / 256
            val high = maxOf(r, g, b)
            val low = minOf(r, g, b)
            val range = (high - low).toDouble()
            if (range < 16 || high < 32 || range / high < 0.12) continue
            chromatic++
            val sector = when (high) {
                r -> (g - b) / range
                g -> 2 + (b - r) / range
                else -> 4 + (r - g) / range
            }
            val bin = ((sector * 2).roundToInt() + 12) % 12
            val weight = (0.25 + range / 255.0) * (1 - 0.5 * abs((high + low) / 255.0 - 1))
            votes[bin] += weight
            red[bin] += weight * r
            green[bin] += weight * g
            blue[bin] += weight * b
        }
        if (visible == 0 || chromatic * 10 < visible) {
            val gray = if (visible == 0) 112 else (luminance / visible).toInt()
            return -0x1000000 or (gray * 0x010101)
        }
        fun neighborhood(v: DoubleArray, i: Int) = v[i] + 0.5 * (v[(i + 11) % 12] + v[(i + 1) % 12])
        val winner = votes.indices.maxBy { neighborhood(votes, it) }
        val weight = neighborhood(votes, winner)
        fun channel(v: DoubleArray) = (neighborhood(v, winner) / weight).roundToInt().coerceIn(0, 255)
        return -0x1000000 or (channel(red) shl 16) or (channel(green) shl 8) or channel(blue)
    }
}
