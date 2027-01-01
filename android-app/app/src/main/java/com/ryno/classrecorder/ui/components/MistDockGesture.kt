package com.ryno.classrecorder.ui.components

import kotlin.math.abs

internal enum class DockGesture { Pending, Horizontal, Cancel }

internal fun classifyDockGesture(dx: Float, dy: Float, slop: Float): DockGesture = when {
    abs(dy) > slop && abs(dy) >= abs(dx) -> DockGesture.Cancel
    abs(dx) > slop -> DockGesture.Horizontal
    else -> DockGesture.Pending
}

/** Finger velocity in anchor-spacings/second; a quick flick projects 120 ms. */
internal fun dockTarget(fraction: Float, anchorsPerSecond: Float, minFlick: Float): Int {
    val projected = fraction + if (abs(anchorsPerSecond) > minFlick) anchorsPerSecond * 0.12f else 0f
    return if (projected >= 0.5f) 1 else 0
}
