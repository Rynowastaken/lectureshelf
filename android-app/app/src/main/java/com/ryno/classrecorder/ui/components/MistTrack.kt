package com.ryno.classrecorder.ui.components

import kotlin.math.abs
import kotlin.math.roundToInt

/** Geometry in reading order. Ignore incomplete measurements / non-finite pointer samples. */
internal object MistTrack {
    private fun clamp(value: Float, last: Int): Float = if (value.isFinite())
        value.coerceIn(0f, last.coerceAtLeast(0).toFloat()) else 0f

    fun start(x: Float, width: Float, inset: Float, step: Float, selected: Int, last: Int, rtl: Boolean): Float {
        val fallback = clamp(selected.toFloat(), last)
        if (last <= 0 || !x.isFinite() || !inset.isFinite() || !width.isFinite() ||
            width <= 2f * inset || width <= 0f || !step.isFinite() || step <= 0f) return fallback
        val logical = if (rtl) width.toDouble() - x else x.toDouble()
        // Double intermediates avoid a finite (but wide) input overflowing before it is clamped.
        val hit = (logical - inset) / step - .5
        return if (abs(hit - fallback) <= .5) fallback else hit.coerceIn(0.0, last.toDouble()).toFloat()
    }

    fun move(before: Float, dx: Float, step: Float, last: Int, rtl: Boolean): Float {
        val at = clamp(before, last)
        if (last <= 0 || !dx.isFinite() || !step.isFinite() || step <= 0f) return at
        val delta = (if (rtl) -dx.toDouble() else dx.toDouble()) / step
        return (at + delta).coerceIn(0.0, last.toDouble()).toFloat()
    }

    /** A short flick can cross a boundary. A held/stationary release settles to the nearest slot. */
    fun release(at: Float, velocityPxSec: Float, idleMillis: Long, step: Float, last: Int, rtl: Boolean): Int {
        val dx = if (idleMillis in 0..90 && step.isFinite() && step > 0f &&
            velocityPxSec.isFinite() && abs(velocityPxSec) > 300f)
            (velocityPxSec * .12f).coerceIn(-step, step) else 0f
        return move(at, dx, step, last, rtl).roundToInt()
    }
}
