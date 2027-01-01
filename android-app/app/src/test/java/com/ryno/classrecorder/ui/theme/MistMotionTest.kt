package com.ryno.classrecorder.ui.theme

import androidx.compose.runtime.BroadcastFrameClock
import com.ryno.classrecorder.ui.components.signedBackTravel
import com.ryno.classrecorder.ui.components.DockMotion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import androidx.compose.animation.core.AnimationVector1D
import com.ryno.classrecorder.ui.components.dockGrabOffset
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.TargetBasedAnimation
import androidx.compose.animation.core.VectorConverter
import com.ryno.classrecorder.ui.components.dockPositionSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Use Compose's real interpolators with a deterministic clock; no emulator or sleeps needed. */
class MistMotionTest {
    private fun sample(spec: FiniteAnimationSpec<Float>, from: Float, to: Float) =
        TargetBasedAnimation(spec, Float.VectorConverter, from, to)

    @Test fun reducedMotionStartsAtDestinationForEntranceExitAndThumbTravel() {
        val reduced = listOf(
            DshMotion.quickTween<Float>(true), DshMotion.standardTween(true),
            DshMotion.collapseTween(true), DshMotion.glideTween(true),
            DshMotion.pressSpring(true), DshMotion.thumbSpring(true)
        )
        for (spec in reduced) for ((from, to) in listOf(0f to 1f, 1f to 0f, 72f to 0f)) {
            val animation = sample(spec, from, to)
            assertEquals(0L, animation.durationNanos)
            for (t in listOf(0L, 16_000_000L, 300_000_000L)) {
                assertEquals(to, animation.getValueFromNanos(t), 0f)
            }
        }
    }

    @Test fun panelAndTintTweensProduceIntermediateFramesInBothDirections() {
        val tweens = listOf(
            DshMotion.quickTween<Float>(), DshMotion.standardTween(),
            DshMotion.collapseTween(), DshMotion.glideTween()
        )
        for (spec in tweens) for ((from, to) in listOf(0f to 1f, 1f to 0f)) {
            val animation = sample(spec, from, to)
            val duration = animation.durationNanos
            assertTrue("Duration too short for a visible transition: $spec", duration >= 120_000_000L)
            assertEquals(from, animation.getValueFromNanos(0), 0f)
            assertEquals(to, animation.getValueFromNanos(duration), 0f)
            val frames = (0..16).map { (animation.getValueFromNanos(duration * it / 16) - from) / (to - from) }
            assertTrue("Expected visible intermediate frames: $frames", frames.count { it > .02f && it < .98f } >= 3)
            assertTrue("Opacity/reveal reversed during transition: $frames",
                frames.zipWithNext().all { (a, b) -> a <= b + .0001f })
        }
    }

    @Test fun actualDockTracksFingerInTheSameFrameAndReducedMotionNeverOvershoots() {
        for ((dragging, reduced) in listOf(true to false, false to true, true to true)) {
            for ((from, to) in listOf(0f to 31.5f, 72f to 20.5f, 0f to 72f)) {
                val movement = sample(dockPositionSpec(dragging, reduced), from, to)
                assertEquals(0L, movement.durationNanos)
                assertEquals(to, movement.getValueFromNanos(0), 0f)
            }
        }
    }

    @Test fun actualDockTapTraversesTheTrackAndSettlesWithBoundedOvershoot() {
        val spec = dockPositionSpec(dragging = false, reduced = false)
        // The actual spring runs in anchors, not px: its rest threshold is <0.11 dp.
        for ((from, to) in listOf(0f to 1f, 1f to 0f)) {
            val travel = sample(spec, from, to)
            assertTrue("Slow settle: ${travel.durationNanos}", travel.durationNanos in 100_000_000L..620_000_000L)
            val path = (0..80).map { frame ->
                (travel.getValueFromNanos(frame * 8_000_000L) - from) / (to - from)
            }
            assertEquals(0f, path.first(), 0.0001f)
            assertTrue("Tab ink would jump endpoints: $path", path.any { it > .15f && it < .85f })
            assertTrue("Thumb should gently overshoot: $path", path.maxOrNull()!! > 1.005f)
            assertTrue("Thumb escaped the capsule: $path", path.all { it in -.0001f..1.06f })
            assertEquals(1f, path.last(), 0.0001f)
        }
    }

    @Test fun releaseAndInterruptionStartAtDisplayedPositionAndKeepVelocity() {
        val spec = dockPositionSpec(dragging = false, reduced = false)
        val at = .42f
        val slow = sample(spec, at, 1f)
        val forward = TargetBasedAnimation(spec, Float.VectorConverter, at, 1f, AnimationVector1D(3.5f))
        assertEquals(at, forward.getValueFromNanos(0L), .00001f)
        assertEquals(3.5f, forward.getVelocityVectorFromNanos(0L).value, .001f)
        assertTrue(forward.getValueFromNanos(16_000_000L) > slow.getValueFromNanos(16_000_000L) + .02f)
        val mid = 32_000_000L
        val displayed = forward.getValueFromNanos(mid)
        val speed = forward.getVelocityVectorFromNanos(mid)
        val back = TargetBasedAnimation(spec, Float.VectorConverter, displayed, 0f, speed)
        assertEquals(displayed, back.getValueFromNanos(0L), .00001f)
        assertEquals(speed.value, back.getVelocityVectorFromNanos(0L).value, .001f)
        assertEquals(0f, back.getValueFromNanos(back.durationNanos), 0f)
        // A finger on the moving disk keeps its offset even when the selected anchor is 1.
        val finger = displayed - .14f
        assertEquals(displayed, finger + dockGrabOffset(finger, displayed, 32f/72f), .00001f)
        assertEquals(0f, dockGrabOffset(-1f, displayed, 32f/72f), 0f)
    }

    @Test fun actualControllerCannotJumpAfterRegrabOrCompleteAStaleSettle() {
        val clock = BroadcastFrameClock()
        val scope = CoroutineScope(Job() + Dispatchers.Unconfined + clock)
        try {
            val dock = DockMotion(0, scope)
            dock.grab()
            dock.move(.46f)
            dock.settle(1, reduced = false, releaseVelocity = 3.5f)
            clock.sendFrame(1_000_000_000L)
            clock.sendFrame(1_016_000_000L)
            val shown = dock.position
            assertTrue("Not actually animating: $shown", shown > .46f && shown < 1f)
            dock.grab()
            assertEquals(shown, dock.position, 0f)
            dock.move(.38f)
            clock.sendFrame(1_032_000_000L)
            assertEquals(.38f, dock.position, 0f) // canceled spring cannot overwrite the finger
            dock.settle(0, reduced = false, releaseVelocity = 0f) // canceled drag returns to selection
            clock.sendFrame(1_048_000_000L)
            clock.sendFrame(1_064_000_000L)
            assertTrue(dock.position < .38f)
            dock.settle(0, reduced = true) // switching system setting in flight must snap immediately
            assertEquals(0f, dock.position, 0f)
            clock.sendFrame(1_080_000_000L)
            assertEquals(0f, dock.position, 0f)
        } finally { scope.cancel() }
    }

    @Test fun predictiveBackMirrorsTheTouchEdgeAndRegrabsAtVisibleProgress() {
        assertEquals(.45f, signedBackTravel(0f, .45f, false), .00001f)
        assertEquals(-.45f, signedBackTravel(0f, .45f, true), .00001f)
        assertEquals(-.18f, signedBackTravel(-.18f, 0f, false), .00001f)
        assertEquals(1f, signedBackTravel(-.18f, 1f, false), .00001f)
        assertEquals(-1f, signedBackTravel(.18f, 1f, true), .00001f)
    }

    @Test fun rootTabsShareACoordinateWithoutAnOpaquePageCutOrGap() {
        val width = 1080f
        val forward = sample(tabAxisSpec(false), 0f, 1f)
        val elapsed = (0..32).map { it * 16_000_000L }
        val coords = elapsed.map { forward.getValueFromNanos(it) }
        assertEquals(0f, coords.first(), 0f)
        assertEquals(1f, coords.last(), 0f)
        assertTrue("No visible crossover", coords.count { it in .02f.. .98f } >= 6)
        assertTrue("Nonmonotonic page spring", coords.zipWithNext().all { (a, b) -> b >= a })
        for (coord in coords) for (dir in listOf(1, -1)) {
            val a = tabAxisOffset(0, coord, width, dir)
            val b = tabAxisOffset(1, coord, width, dir)
            assertEquals("Pages must stay adjacent, never overlap", dir * width, b - a, .0001f)
            assertTrue("Old page is no longer visible too early", tabPageVisible(0, 1, coord, false) == (coord != 1f))
            assertTrue(tabPageVisible(1, 1, coord, false))
            assertEquals(1, (0..1).count { tabPageInteractive(it, 1, true) })
            assertTrue(!tabPageInteractive(0, 1, true))
            assertEquals(0, (0..1).count { tabPageInteractive(it, 1, false) })
        }
    }

    @Test fun inFlightTabReversalRetainsBothDisplayedOffsetsAndVelocity() {
        val spec = tabAxisSpec(false)
        val forward = sample(spec, 0f, 1f)
        val t = 64_000_000L
        val at = forward.getValueFromNanos(t)
        val reverse = TargetBasedAnimation(spec, Float.VectorConverter, at, 0f,
            forward.getVelocityVectorFromNanos(t))
        for (page in 0..1) {
            assertEquals(tabAxisOffset(page, at, 1080f, 1),
                tabAxisOffset(page, reverse.getValueFromNanos(0), 1080f, 1), .0001f)
            assertTrue(tabPageVisible(page, 0, at, false))
        }
        assertEquals(forward.getVelocityVectorFromNanos(t).value, reverse.getVelocityVectorFromNanos(0).value, .001f)
        assertEquals(0f, reverse.getValueFromNanos(reverse.durationNanos), 0f)
        assertTrue(!tabPageVisible(1, 0, 0f, false))
        val reduced = sample(tabAxisSpec(true), at, 0f)
        assertEquals(0L, reduced.durationNanos)
        assertEquals(0f, reduced.getValueFromNanos(0), 0f)
        assertTrue(!tabPageVisible(1, 0, at, true))
    }

    @Test fun settingsStackBackCancelAndCommitContinueFromTheDisplayedPosition() {
        val clock = BroadcastFrameClock()
        val scope = CoroutineScope(Job() + Dispatchers.Unconfined + clock)
        try {
            var now = 1_000_000_000L
            fun tick(frames: Int = 1) { repeat(frames) { clock.sendFrame(now); now += 16_000_000L } }
            val root = SettingsAxis(false, scope)
            val child = SettingsAxis(false, scope)
            root.settle(true, false)
            tick(6)
            assertTrue(root.position in .1f.. .95f)
            val rootAt = root.position
            val from = root.beginBack()
            assertEquals(rootAt, from, 0f)
            root.followBack(from, .4f, false)
            val scrubbing = root.position
            assertEquals(from * .6f, scrubbing, .0001f)
            tick(4)
            assertEquals(scrubbing, root.position, 0f) // canceled push cannot overwrite finger
            root.settle(true, false)
            assertEquals(scrubbing, root.position, 0f)
            tick(48)
            assertEquals(1f, root.position, 0f)
            child.settle(true, false)
            tick(48)
            assertEquals(1f, child.position, 0f)
            val childFrom = child.beginBack()
            child.followBack(childFrom, .67f, false)
            val visible = child.position
            val left = tabAxisOffset(0, visible, 1080f, 1)
            val right = tabAxisOffset(1, visible, 1080f, 1)
            child.settle(false, false)
            assertEquals(left, tabAxisOffset(0, child.position, 1080f, 1), 0f)
            assertEquals(right, tabAxisOffset(1, child.position, 1080f, 1), 0f)
            tick(48)
            assertEquals(0f, child.position, 0f)
            assertEquals(1f, root.position, 0f) // inner Back must not dismiss outer Settings
            root.settle(false, false)
            tick(5)
            val closing = root.position
            assertTrue(closing in .05f.. .99f)
            root.settle(true, false) // re-open during close
            assertEquals(closing, root.position, 0f)
            tick(48)
            assertEquals(1f, root.position, 0f)
        } finally { scope.cancel() }
    }

    @Test fun settingsReducedMotionSnapsAndNeverResurrectsCanceledSpring() {
        val clock = BroadcastFrameClock()
        val scope = CoroutineScope(Job() + Dispatchers.Unconfined + clock)
        try {
            val axis = SettingsAxis(false, scope)
            axis.settle(true, false)
            clock.sendFrame(1_000_000_000L)
            clock.sendFrame(1_064_000_000L)
            assertTrue(axis.position in .01f.. .99f)
            axis.settle(true, true)
            assertEquals(1f, axis.position, 0f)
            clock.sendFrame(1_080_000_000L)
            assertEquals(1f, axis.position, 0f)
            axis.followBack(axis.beginBack(), .85f, true)
            assertEquals(1f, axis.position, 0f)
            axis.settle(false, true)
            assertEquals(0f, axis.position, 0f)
        } finally { scope.cancel() }
    }

    @Test fun singleLivePageKeepsLegibleInkFromFirstFrame() {
        val take = (0..20).map { pageInk(it / 20f) }
        assertTrue(take.first() >= .85f)
        assertTrue(take.zipWithNext().all { (a, b) -> b >= a })
        assertEquals(1f, take.last(), .0001f)
    }

    @Test fun thumbGlidesBetweenAnchorsAndSettlesAfterMidflightReversal() {
        val spec = DshMotion.thumbSpring<Float>()
        val forward = sample(spec, 0f, 72f)
        val t = 48_000_000L
        val at = forward.getValueFromNanos(t)
        assertTrue("Thumb jumped instead of moving: $at", at > 1f && at < 71f)
        val velocity = forward.getVelocityVectorFromNanos(t)
        val reverse = TargetBasedAnimation(spec, Float.VectorConverter, at, 0f, velocity)
        assertEquals(at, reverse.getValueFromNanos(0), .001f)
        assertEquals(0f, reverse.getValueFromNanos(reverse.durationNanos), .001f)
        assertTrue(reverse.durationNanos > 16_000_000L)
        assertTrue(reverse.durationNanos < 1_000_000_000L)
    }
}
