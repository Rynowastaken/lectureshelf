package com.ryno.classrecorder.ui.screens

import kotlin.math.abs

/** Measured row origins in physical pixels, including the divider after each row. */
internal object FilenameDragSlots {
    fun tops(order: List<String>, heights: Map<String, Int>, divider: Int): List<Int> =
        order.runningFold(0) { y, name -> y + (heights[name] ?: 1).coerceAtLeast(1) + divider.coerceAtLeast(0) }

    fun destination(tops: List<Int>, enabledCount: Int, from: Int, travel: Float): Int {
        val n = enabledCount.coerceIn(0, (tops.size - 1).coerceAtLeast(0))
        if (from !in 0 until n || !travel.isFinite()) return from
        return (0 until n).minByOrNull { abs(tops[it] - (tops[from] + travel)) } ?: from
    }

    fun move(tops: List<Int>, enabledCount: Int, from: Int, travel: Float, delta: Float): Float {
        val n = enabledCount.coerceIn(0, (tops.size - 1).coerceAtLeast(0))
        if (from !in 0 until n) return 0f
        val baseline = if (travel.isFinite()) travel else 0f
        val change = if (delta.isFinite()) delta else 0f
        return (baseline + change).coerceIn(-tops[from].toFloat(), (tops[n - 1] - tops[from]).toFloat())
    }
}
