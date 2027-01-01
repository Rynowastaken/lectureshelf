package com.ryno.classrecorder.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.ryno.classrecorder.ui.theme.AppShape
import com.ryno.classrecorder.ui.theme.ClassRecorderTheme
import com.ryno.classrecorder.ui.theme.DshMotion
import com.ryno.classrecorder.ui.theme.GlassTier
import kotlin.math.roundToInt

/** A normal two-state accessibility switch, with a thumb that also follows a horizontal drag. */
@Composable
fun MistSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    MistSwitchImpl(checked, onCheckedChange, modifier, enabled, ownsTap = true)
}

/** In a toggle row the row owns the single accessibility target; only the thumb handles drag. */
@Composable
internal fun MistSwitchImpl(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier,
    enabled: Boolean,
    ownsTap: Boolean
) {
    val scheme = MaterialTheme.colorScheme
    val reduced = ClassRecorderTheme.reducedMotion
    val dark = ClassRecorderTheme.surfaces.darkTheme
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val callback by rememberUpdatedState(onCheckedChange)
    val current by rememberUpdatedState(checked)
    var scrub by remember { mutableStateOf<Float?>(null) }
    val settled by animateFloatAsState(
        scrub ?: if (checked) 1f else 0f,
        tween(if (reduced || scrub != null) 0 else 240, easing = CubicBezierEasing(.2f, .8f, .2f, 1f)),
        label = "switchSettle"
    )
    val position = scrub ?: settled
    val grip by animateFloatAsState(
        if (!reduced && scrub != null) 1.12f else 1f, DshMotion.quickTween(reduced), label = "switchGrip"
    )
    val canChange = enabled && onCheckedChange != null
    val tap = if (ownsTap && onCheckedChange != null) {
        Modifier.toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange)
    } else Modifier
    val drag = if (canChange) Modifier.pointerInput(rtl) {
        val direction = if (rtl) -1f else 1f
        val span = 20.dp.toPx()
        try {
            detectHorizontalDragGestures(
                onDragStart = { scrub = if (current) 1f else 0f },
                onDragCancel = { scrub = null },
                onDragEnd = {
                    val next = (scrub ?: if (current) 1f else 0f) >= .5f
                    scrub = null
                    if (next != current) callback?.invoke(next)
                },
                onHorizontalDrag = { change, dx ->
                    change.consume()
                    val start = scrub ?: if (current) 1f else 0f
                    scrub = (start + dx * direction / span).coerceIn(0f, 1f)
                }
            )
        } finally { scrub = null }
    } else Modifier
    Box(modifier.size(52.dp, 48.dp).then(tap).then(drag).alpha(if (enabled) 1f else .45f),
        contentAlignment = Alignment.Center) {
        Box(
            Modifier.size(52.dp, 32.dp).clip(CircleShape)
                .background(lerp(if (dark) scheme.outlineVariant else scheme.outline, scheme.primary, position)),
            contentAlignment = Alignment.CenterStart
        ) {
            Box(
                Modifier.offset { IntOffset((4.dp.toPx() + 20.dp.toPx() * position).roundToInt(), 0) }
                    .size(24.dp).graphicsLayer {
                        scaleX = (.84f + position * .08f) * grip
                        scaleY = scaleX
                    }.clip(CircleShape)
                    .background(lerp(if (dark) scheme.onSurfaceVariant else Color.White, scheme.onPrimary, position))
            )
        }
    }
}

/** Keeps platform queuing, timeout and accessibility announcements, without the inverse-white popup. */
@Composable
fun MistSnackbarHost(hostState: SnackbarHostState, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    SnackbarHost(hostState, modifier) { data ->
        GlassSurface(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp),
            tier = GlassTier.Chrome, shape = AppShape.radiusLg,
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
        ) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(data.visuals.message, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurface)
                data.visuals.actionLabel?.let { label ->
                    TextButton(onClick = data::performAction, shape = AppShape.radiusSm) {
                        Text(label, color = scheme.primary)
                    }
                }
                if (data.visuals.withDismissAction) {
                    IconButton(onClick = data::dismiss) {
                        Icon(DshIcons.Close, contentDescription = "Dismiss", tint = scheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}
