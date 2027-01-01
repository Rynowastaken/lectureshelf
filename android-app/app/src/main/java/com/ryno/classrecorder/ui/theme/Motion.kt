package com.ryno.classrecorder.ui.theme

import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * DSH Go motion tokens & live system Reduce Motion observer, ported from motion.dart.
 */
object DshMotion {
    const val QUICK_MS = 160
    const val STANDARD_MS = 240
    const val COLLAPSE_MS = 280
    const val EMPHASIZED_MS = 340

    const val PRESS_SCALE = 0.97f

    val StandardEasing: Easing = FastOutSlowInEasing
    val GlideEasing: Easing = CubicBezierEasing(0.32f, 0.72f, 0.0f, 1.0f)
    val CollapseEasing: Easing = CubicBezierEasing(0.65f, 0.0f, 0.35f, 1.0f)

    fun <T> pressSpring(reduced: Boolean = false): FiniteAnimationSpec<T> =
        if (reduced) tween(0)
        else spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow)

    fun <T> thumbSpring(reduced: Boolean = false): FiniteAnimationSpec<T> =
        if (reduced) tween(0)
        else spring(dampingRatio = 0.84f, stiffness = 520f)

    fun <T> quickTween(reduced: Boolean = false): TweenSpec<T> =
        tween(durationMillis = if (reduced) 0 else QUICK_MS, easing = StandardEasing)

    fun <T> standardTween(reduced: Boolean = false): TweenSpec<T> =
        tween(durationMillis = if (reduced) 0 else STANDARD_MS, easing = StandardEasing)

    fun <T> collapseTween(reduced: Boolean = false): TweenSpec<T> =
        tween(durationMillis = if (reduced) 0 else COLLAPSE_MS, easing = CollapseEasing)

    fun <T> glideTween(reduced: Boolean = false): TweenSpec<T> =
        tween(durationMillis = if (reduced) 0 else EMPHASIZED_MS, easing = GlideEasing)
}

// A live page is replaced, not crossfaded with an outgoing page: never fade the only
// rendered text to zero. Direction gives a small spatial cue without replaying a launch.
internal fun pageInk(progress: Float) = .86f + .14f * progress.coerceIn(0f, 1f)

internal class PageArrival(
    val progress: Animatable<Float, AnimationVector1D>,
    val direction: Int
)

@Composable
internal fun <K> rememberPageArrival(
    page: K, reduced: Boolean, direction: (K, K) -> Int
): PageArrival {
    var previous by remember { mutableStateOf(page) }
    val arrival = remember(page) {
        PageArrival(Animatable(if (previous == page || reduced) 1f else 0f), direction(previous, page))
    }
    SideEffect { previous = page }
    LaunchedEffect(arrival, reduced) {
        if (reduced) arrival.progress.snapTo(1f)
        else if (arrival.progress.value < 1f)
            arrival.progress.animateTo(1f, tween(185, easing = DshMotion.GlideEasing))
    }
    return arrival
}

// Adjacent destinations share one reversible coordinate, independent of composition timing.
internal fun tabAxisSpec(reduced: Boolean): FiniteAnimationSpec<Float> =
    if (reduced) tween(0) else spring(dampingRatio = 1f, stiffness = 440f, visibilityThreshold = .001f)

internal fun tabAxisOffset(page: Int, position: Float, widthPx: Float, readingDirection: Int): Float =
    (page - position.coerceIn(0f, 1f)) * widthPx * readingDirection

internal fun tabPageInteractive(page: Int, selected: Int, revealed: Boolean): Boolean =
    page == selected && revealed

internal fun tabPageVisible(page: Int, selected: Int, position: Float, snap: Boolean): Boolean =
    page == selected || (!snap && position.coerceIn(0f, 1f) != selected.toFloat())

/** One stack coordinate for a paired push/pop, including an interruptible system back swipe. */
@Stable
internal class SettingsAxis(open: Boolean, private val scope: CoroutineScope) {
    var position by mutableFloatStateOf(if (open) 1f else 0f)
        private set
    private var target = open
    private var animation: Job? = null
    private var velocity = 0f
    private var held = false

    fun beginBack(): Float {
        animation?.cancel()
        held = true
        velocity = 0f
        return position
    }

    fun followBack(from: Float, progress: Float, reduced: Boolean) {
        if (held && !reduced) position = from * (1f - progress.coerceIn(0f, 1f))
    }

    fun settle(open: Boolean, reduced: Boolean) {
        val at = if (open) 1f else 0f
        if (!held && target == open &&
            ((!reduced && animation?.isActive == true) || position == at)) return
        held = false
        target = open
        animation?.cancel()
        if (reduced) { position = at; velocity = 0f; return }
        animation = scope.launch {
            animate(position, at, initialVelocity = velocity, animationSpec = tabAxisSpec(false)) { value, speed ->
                position = value
                velocity = speed
            }
            position = at
            velocity = 0f
        }
    }
}

@Composable
internal fun rememberSettingsAxis(open: Boolean, reduced: Boolean): SettingsAxis {
    val scope = rememberCoroutineScope()
    val axis = remember { SettingsAxis(open, scope) }
    LaunchedEffect(open, reduced) { axis.settle(open, reduced) }
    return axis
}

val LocalReducedMotion = staticCompositionLocalOf { false }

private fun readAnimatorReduced(resolver: android.content.ContentResolver): Boolean =
    runCatching {
        Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }.getOrDefault(false)

@Composable
fun rememberReducedMotion(): Boolean {
    val context = LocalContext.current
    val resolver = context.contentResolver
    var reduced by remember(resolver) { mutableStateOf(readAnimatorReduced(resolver)) }

    DisposableEffect(resolver) {
        val uri = Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE)
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                reduced = readAnimatorReduced(resolver)
            }
        }
        runCatching { resolver.registerContentObserver(uri, false, observer) }
        onDispose {
            runCatching { resolver.unregisterContentObserver(observer) }
        }
    }
    return reduced
}
