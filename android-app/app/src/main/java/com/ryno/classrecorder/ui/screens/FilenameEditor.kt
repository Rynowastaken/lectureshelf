package com.ryno.classrecorder.ui.screens

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import com.ryno.classrecorder.ui.theme.tabular
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.ryno.classrecorder.core.AppDefaults
import com.ryno.classrecorder.ui.components.*
import com.ryno.classrecorder.ui.theme.ClassRecorderTheme

@Composable
internal fun FilenameEditor(
    template: String, dateFormat: String, preview: String, sampleValues: Map<String, String>,
    onTemplate: (String) -> Unit, onDateFormat: (String) -> Unit,
    onReset: () -> Unit, onSave: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val active = FilenameParts.included(template)
    val ordered = active + FilenameParts.labels.keys.filterNot { it in active }
    val latestTemplate by rememberUpdatedState(template)
    val latestUpdate by rememberUpdatedState(onTemplate)
    var expanded by rememberSaveable { mutableStateOf(false) }
    var held by remember { mutableStateOf<String?>(null) }
    var travel by remember { mutableFloatStateOf(0f) }
    val reduced = ClassRecorderTheme.reducedMotion
    val density = LocalDensity.current
    val dividerPx = with(density) { .5.dp.roundToPx().coerceAtLeast(1) }
    val rowHeights = remember(density) { mutableStateMapOf<String, Int>() }
    val tops = FilenameDragSlots.tops(ordered, rowHeights, dividerPx)
    val ready = ordered.all(rowHeights::containsKey)
    val heldIndex = held?.let(active::indexOf) ?: -1
    val destination = if (heldIndex >= 0) {
        FilenameDragSlots.destination(tops, active.size, heldIndex, travel)
    } else -1

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Example filename", modifier = Modifier.padding(horizontal = 4.dp),
            style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
        MistSettingsCodeWell(preview)
    }
    ListPageCard(title = "Filename parts", footer = "Drag the handles to change the order.",
        contentPadding = PaddingValues(0.dp)) {
        ordered.forEachIndexed { index, name ->
            key(name) {
                val enabled = name in active
                val label = FilenameParts.labels.getValue(name)
                val idx = active.indexOf(name)
                val move = { delta: Int -> latestUpdate(FilenameParts.move(latestTemplate, name, delta)) }
                val heldSpan = if (heldIndex >= 0) tops[heldIndex + 1] - tops[heldIndex] else 0
                val dragging = held == name
                val drag = when {
                    dragging -> travel
                    heldIndex >= 0 && idx > heldIndex && idx <= destination -> -heldSpan.toFloat()
                    heldIndex >= 0 && idx >= destination && idx < heldIndex -> heldSpan.toFloat()
                    else -> 0f
                }
                val y = tops[index].toFloat()
                // Animate screen-space slots rather than local offsets. When the order commits,
                // the layout origin changes, but each item's visible position must stay continuous.
                val shift = if (ready && !reduced) {
                    val absolute by animateFloatAsState(y + drag, tween(
                        if (dragging) 0 else if (held != null) 200 else 220,
                        easing = CubicBezierEasing(.2f, .8f, .2f, 1f)
                    ), label = "filenameRowSlot")
                    if (dragging) drag else absolute - y
                } else drag
                val lifted by animateFloatAsState(
                    if (dragging && !reduced) 1f else 0f, tween(if (reduced) 0 else 150), label = "filenameRowLift"
                )
                Row(
                    Modifier.fillMaxWidth().onSizeChanged { rowHeights[name] = it.height.coerceAtLeast(1) }
                        .zIndex(if (dragging) 2f else if (lifted > 0f) 1f else 0f)
                        .graphicsLayer {
                            translationY = shift
                            scaleX = 1f + .02f * lifted
                            scaleY = scaleX
                            shape = RoundedCornerShape(16.dp)
                            shadowElevation = 10.dp.toPx() * lifted
                        }.then(if (dragging || lifted > 0f)
                            Modifier.background(colors.surfaceContainerHigh, RoundedCornerShape(16.dp))
                        else Modifier),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        Modifier.weight(1f).heightIn(min = 56.dp)
                            .toggleable(enabled, role = Role.Checkbox) { onTemplate(FilenameParts.toggle(template, name)) }
                            .padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        val shape = RoundedCornerShape(7.dp)
                        Box(
                            Modifier.size(26.dp).background(if (enabled) colors.primary else Color.Transparent, shape)
                                .border(if (enabled) 1.dp else 1.8.dp, if (enabled) colors.primary else colors.outline, shape),
                            contentAlignment = Alignment.Center
                        ) {
                            if (enabled) Icon(DshIcons.Check, null, tint = colors.onPrimary, modifier = Modifier.size(17.dp))
                        }
                        Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge.copy(
                            fontWeight = if (enabled) FontWeight.SemiBold else FontWeight.Normal),
                            color = if (enabled) colors.onSurface else colors.onSurfaceVariant)
                        val example = if (name == "date") RecordingNames.styleExample(dateFormat) else sampleValues[name].orEmpty()
                        if (example.isNotBlank()) Text(example,
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyMedium.tabular(),
                            color = if (enabled) colors.onSurfaceVariant else ClassRecorderTheme.dshColors.textTertiary,
                            textAlign = TextAlign.End, maxLines = 2, overflow = TextOverflow.Ellipsis)

                    }
                    if (enabled && active.size > 1) {
                        Box(
                            Modifier.size(48.dp).semantics {
                                contentDescription = "Reorder $label"
                                stateDescription = "${idx + 1} of ${active.size}"
                                customActions = buildList {
                                    if (idx > 0) add(CustomAccessibilityAction("Move earlier") { move(-1); true })
                                    if (idx < active.lastIndex) add(CustomAccessibilityAction("Move later") { move(1); true })
                                }
                            }.onKeyEvent {
                                if (it.type != KeyEventType.KeyDown) false else when (it.key) {
                                    Key.DirectionUp -> { move(-1); true }
                                    Key.DirectionDown -> { move(1); true }
                                    else -> false
                                }
                            }.focusable()
                            .pointerInput(name, idx, active.size, tops, ready) {
                                if (!ready) return@pointerInput
                                try {
                                    detectVerticalDragGestures(
                                        onDragStart = { held = name; travel = 0f },
                                        onDragEnd = {
                                            val dest = FilenameDragSlots.destination(tops, active.size, idx, travel)
                                            held = null
                                            travel = 0f
                                            move(dest - idx)
                                        },
                                        onDragCancel = { held = null; travel = 0f }
                                    ) { change, delta ->
                                        change.consume()
                                        travel = FilenameDragSlots.move(tops, active.size, idx, travel, delta)
                                    }
                                } finally {
                                    // A font/layout change or leaving the page can also cancel this input.
                                    if (held == name) { held = null; travel = 0f }
                                }
                            },
                            contentAlignment = Alignment.Center
                        ) { Icon(DshIcons.DragHandle, null, tint = colors.onSurfaceVariant) }
                    } else Spacer(Modifier.width(48.dp))
                }
                if (index != ordered.lastIndex) ListCardDivider(startIndent = 58.dp)
            }
        }
    }
    val styles = listOf("yyyy-MM-dd" to "2026-11-18", "MM-dd" to "11-18", "yyyyMMdd" to "20261118")
    val selectedCustom = dateFormat !in styles.map { it.first }
    Text("Date style", style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
    val visibleStyles = if (selectedCustom) styles + (dateFormat to RecordingNames.styleExample(dateFormat)) else styles
    SegmentedPill(segments = visibleStyles.map { PillSegment(it.first, it.second) }, selected = dateFormat, onSelect = onDateFormat)
    ListPageCard {
        ListPageRow(title = "Custom pattern", onClick = { expanded = !expanded },
            trailing = { Icon(if (expanded) DshIcons.ExpandLess else DshIcons.ExpandMore, null) })
        if (expanded) Column(
            Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            DshTextField(value = template, onValueChange = onTemplate, label = "Filename pattern", placeholder = AppDefaults.FILENAME_TEMPLATE, mono = true)
            Text("More date styles", style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
            // Every named date style supported by the recording engine.
            listOf("yyyy.MM.dd" to "2026.11.18", "dd-MM-yyyy" to "18-11-2026", "MM.dd" to "11.18", "MMM dd" to "Nov 18", "yyyy-MM-dd EEE" to "2026-11-18 Wed").forEach { (format, label) ->
                ListPageRow(title = label, onClick = { onDateFormat(format) }, role = Role.RadioButton,
                    modifier = Modifier.semantics { selected = format == dateFormat },
                    showChevron = false, trailing = { if (format == dateFormat) Icon(DshIcons.Check, null) })
            }
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        DshSecondaryButton(label = "Restore defaults", onClick = onReset, modifier = Modifier.weight(1f), labelMaxLines = 2)
        DshPrimaryButton(label = "Save", enabled = template.isNotBlank(), onClick = onSave, modifier = Modifier.weight(1f))
    }
}

/** Recessed 14sp code sample from the original Settings prototype. Text may wrap
 * for long real filenames or addresses instead of hiding an actionable value. */
@Composable
internal fun MistSettingsCodeWell(value: String) {
    val colors = ClassRecorderTheme.dshColors
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
        .background(colors.codeWellBg).padding(horizontal = 14.dp, vertical = 12.dp)) {
        Text(value, style = ClassRecorderTheme.mono.mono.copy(fontSize = 14.sp, lineHeight = 21.sp),
            color = colors.codeWellFg)
    }
}
