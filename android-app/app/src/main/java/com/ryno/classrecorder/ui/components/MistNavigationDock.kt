package com.ryno.classrecorder.ui.components

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.ryno.classrecorder.ui.theme.ClassRecorderTheme
import com.ryno.classrecorder.ui.theme.DshMotion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs

internal fun dockPositionSpec(dragging: Boolean, reduced: Boolean): FiniteAnimationSpec<Float> =
    if (dragging || reduced) snap() else spring(dampingRatio = .82f, stiffness = 560f,
        visibilityThreshold = .0015f) // ~0.1 dp at the actual 72 dp interval

// One writer on the UI thread. While held, no animation chases (or lags behind) the finger.
// A release starts at the last displayed position; a second tap starts at the old spring's velocity.
@Stable
internal class DockMotion(initial: Int, private val scope: CoroutineScope) {
    var position by mutableFloatStateOf(initial.toFloat())
        private set
    var dragging by mutableStateOf(false)
        private set
    private var velocity = 0f
    private var target = initial
    private var animation: Job? = null

    fun grab() {
        animation?.cancel()
        dragging = true
        velocity = 0f
    }

    fun move(at: Float) { if (dragging) position = at }

    fun settle(to: Int, reduced: Boolean, releaseVelocity: Float? = null) {
        val end = to.toFloat()
        if (!dragging && target == to && releaseVelocity == null &&
            ((!reduced && animation?.isActive == true) || position == end)) return
        dragging = false
        target = to
        animation?.cancel()
        if (reduced) { position = end; velocity = 0f; return }
        // A noisy two-sample flick must never fling the thumb out of its capsule.
        val speed = (releaseVelocity ?: velocity).coerceIn(-6f, 6f)
        animation = scope.launch {
            animate(position, end, initialVelocity = speed, animationSpec = dockPositionSpec(false, false)) { x, v ->
                position = x
                velocity = v
            }
            position = end
            velocity = 0f
        }
    }
}

internal fun dockGrabOffset(finger: Float, visible: Float, radius: Float) =
    if (abs(finger - visible) <= radius) visible - finger else 0f

/** The two destinations form one selectable group. Recording is deliberately a separate action. */
@Composable
fun MistNavigationDock(
    selectedTab: Int,
    recording: Boolean,
    onSelectTab: (Int) -> Unit,
    onRecord: () -> Unit,
    modifier: Modifier = Modifier
) {
    val reduce = ClassRecorderTheme.reducedMotion
    val dark = ClassRecorderTheme.surfaces.darkTheme
    val scheme = MaterialTheme.colorScheme
    val shell = if (dark) Color(0xFF0D0F14) else Color.White
    val rec = if (dark) Color(0xFFFFA197) else Color(0xFFAB3934)
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val haptic = LocalHapticFeedback.current
    val selected by rememberUpdatedState(selectedTab)
    val navigate by rememberUpdatedState(onSelectTab)
    val scope = rememberCoroutineScope()
    val motion = remember { DockMotion(selectedTab, scope) }
    val reduceNow by rememberUpdatedState(reduce)
    LaunchedEffect(selectedTab, reduce) {
        if (!motion.dragging) motion.settle(selectedTab, reduce)
    }
    var velocityStretch by remember { mutableStateOf(0f) }
    val lift by animateFloatAsState(
        if (motion.dragging && !reduce) 1f else 0f,
        animationSpec = DshMotion.quickTween(reduce),
        label = "Dock thumb lift"
    )
    val stretch by animateFloatAsState(
        if (motion.dragging && !reduce) velocityStretch else 0f,
        animationSpec = DshMotion.quickTween(reduce),
        label = "Dock thumb stretch"
    )
    val step = 72.dp
    fun thumbScaleX() = 1f + (3f * lift + stretch) / 32f
    fun thumbScaleY() = 1f + (3f * lift - stretch / 2f) / 32f
    val recSource = remember { MutableInteractionSource() }
    val recPressed by recSource.collectIsPressedAsState()
    val recScale by animateFloatAsState(
        if (recPressed && !reduce) .97f else 1f, DshMotion.pressSpring(reduce), label = "Record press"
    )
    val live by animateFloatAsState(
        if (recording) 1f else 0f, DshMotion.quickTween(reduce), label = "Record to stop"
    )
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.shadow(8.dp, CircleShape).clip(CircleShape).background(shell)
                .selectableGroup()
                .pointerInput(rtl) {
                    val sign = if (rtl) -1f else 1f
                    val interval = step.toPx()
                    // All geometry is in logical (start-to-end) coordinates.
                    fun fraction(x: Float): Float {
                        val logical = if (rtl) size.width - x else x
                        return (logical - 36.dp.toPx()) / interval
                    }
                    // The reference allows just 12% travel beyond either anchor under the finger.
                    fun rubberBand(x: Float) = when {
                        x < 0f -> (x * .12f).coerceAtLeast(-.25f)
                        x > 1f -> (1f + (x - 1f) * .12f).coerceAtMost(1.25f)
                        else -> x
                    }
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        var firstDrag: PointerInputChange? = null
                        while (firstDrag == null) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                            if (!change.pressed || change.isConsumed) return@awaitEachGesture // unclaimed tap
                            if (event.changes.count { it.pressed } > 1) {
                                change.consume()
                                return@awaitEachGesture
                            }
                            val delta = change.position - down.position
                            when (classifyDockGesture(delta.x, delta.y, viewConfiguration.touchSlop)) {
                                DockGesture.Cancel -> {
                                    // Cancel the destination's tap too; a vertical swipe is not a tab selection.
                                    change.consume()
                                    return@awaitEachGesture
                                }
                                DockGesture.Horizontal -> { change.consume(); firstDrag = change }
                                DockGesture.Pending -> Unit
                            }
                        }
                        val claimed = firstDrag
                        val at = fraction(down.position.x)
                        val start = motion.position
                        // Grab inside the selected disk without centering it under the finger.
                        val grab = dockGrabOffset(at, start, 32.dp.toPx() / interval)
                        motion.grab()
                        val tracker = VelocityTracker()
                        tracker.addPosition(down.uptimeMillis, down.position)
                        tracker.addPosition(claimed.uptimeMillis, claimed.position)
                        var x = rubberBand(fraction(claimed.position.x) + grab)
                        var previous = selected
                        var lastMotion = claimed.uptimeMillis
                        motion.move(x)
                        try {
                            val completed = horizontalDrag(claimed.id) { change ->
                                tracker.addPosition(change.uptimeMillis, change.position)
                                val dt = (change.uptimeMillis - lastMotion).coerceAtLeast(1)
                                velocityStretch = (abs(change.position.x - change.previousPosition.x) / density / dt * 4f)
                                    .coerceAtMost(5f)
                                lastMotion = change.uptimeMillis
                                x = rubberBand(fraction(change.position.x) + grab)
                                motion.move(x)
                                val side = if (x >= .5f) 1 else 0
                                if (side != previous) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    previous = side
                                }
                                change.consume()
                            }
                            if (completed) {
                                val stale = (currentEvent.changes.firstOrNull()?.uptimeMillis ?: lastMotion) - lastMotion > 90
                                val velocity = if (stale) 0f else sign * tracker.calculateVelocity().x / interval
                                val target = dockTarget(x, velocity, 300.dp.toPx() / interval)
                                motion.settle(target, reduceNow, velocity)
                                navigate(target)
                            }
                        } finally {
                            if (motion.dragging) motion.settle(selected, reduceNow, 0f)
                            velocityStretch = 0f
                        }
                    }
                }.padding(4.dp)
        ) {
            Box(Modifier.align(Alignment.CenterStart).size(64.dp)
                .graphicsLayer {
                    translationX = (if (rtl) -1f else 1f) * step.toPx() * motion.position
                    scaleX = thumbScaleX(); scaleY = thumbScaleY()
                }
                .background(scheme.primary, CircleShape))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(DshIcons.Today to "Today", DshIcons.Recordings to "Recordings").forEachIndexed { i, (icon, name) ->
                    Box(
                        Modifier.size(64.dp).clip(CircleShape)
                            .selectable(selectedTab == i, role = Role.Tab, onClick = { motion.settle(i, reduce); navigate(i) }),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(icon, name, Modifier.size(28.dp), tint = scheme.onSurfaceVariant)
                        // Repaint only the pixels covered by the pill: the glyph never jumps
                        // wholesale to its selected color midway through a slow finger drag.
                        Icon(icon, null, Modifier.size(28.dp).drawWithCache {
                            val mask = Path()
                            onDrawWithContent {
                                val dx = (if (rtl) -1f else 1f) * step.toPx() * (motion.position - i)
                                val cx = size.width / 2f + dx
                                val cy = size.height / 2f
                                val rx = 32.dp.toPx() * thumbScaleX()
                                val ry = 32.dp.toPx() * thumbScaleY()
                                mask.reset()
                                mask.addOval(Rect(cx - rx, cy - ry, cx + rx, cy + ry))
                                clipPath(mask) { this@onDrawWithContent.drawContent() }
                            }
                        }, tint = scheme.onPrimary)
                    }
                }
            }
        }
        Box(
            Modifier.size(72.dp).semantics { contentDescription = if (recording) "Stop and save" else "Record" }
                .clickable(interactionSource = recSource, indication = null, role = Role.Button, onClick = onRecord)
                .graphicsLayer { scaleX = recScale; scaleY = recScale }
                .shadow(8.dp, CircleShape).clip(CircleShape).background(lerp(shell, rec, live)),
            contentAlignment = Alignment.Center
        ) {
            if (live < 1f) Icon(DshIcons.Mic, null, Modifier.size(30.dp).graphicsLayer {
                alpha = 1f - live; scaleX = 1f - .18f * live; scaleY = scaleX
            }, tint = rec)
            if (live > 0f) Icon(DshIcons.Stop, null, Modifier.size(30.dp).graphicsLayer {
                alpha = live; scaleX = .82f + .18f * live; scaleY = scaleX
            }, tint = if (dark) Color(0xFF381719) else Color.White)
        }
    }
}
