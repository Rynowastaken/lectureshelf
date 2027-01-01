package com.ryno.classrecorder.ui.screens

import android.os.Build
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.ryno.classrecorder.ui.*
import com.ryno.classrecorder.ui.components.*
import com.ryno.classrecorder.ui.theme.AppAccent
import com.ryno.classrecorder.ui.theme.ClassRecorderTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AppearanceEditor(
    themeMode: DshThemeMode, accentId: String, photoPath: String?, importing: Boolean, blur: Float,
    onMode: (DshThemeMode) -> Unit, onAccent: (String) -> Unit, onRestorePreset: () -> Unit,
    onBlur: (Float) -> Unit, onBlurFinished: () -> Unit, onPick: () -> Unit, onClear: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val revision = CustomBackgroundRevision.value
    val thumbnail by produceState<ImageBitmap?>(null, photoPath, revision) {
        value = if (photoPath == null) null
            else withContext(Dispatchers.IO) { runCatching { CustomBackground.thumbnail(context) }.getOrNull() }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Theme", modifier = Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
        SegmentedPill(
            segments = listOf(PillSegment(DshThemeMode.LIGHT, "Light"), PillSegment(DshThemeMode.DARK, "Dark"), PillSegment(DshThemeMode.SYSTEM, "System")),
            selected = themeMode, onSelect = onMode,
        )
    }
    ListPageCard(title = "Color", contentPadding = PaddingValues(0.dp)) {
        PresetSwatches(accentId, onAccent)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            SettingsSwitchTile(
                title = "Match my wallpaper", subtitle = "Uses your home screen color",
                checked = accentId == AppAccent.WALLPAPER_ID,
                onCheckedChange = { if (it) onAccent(AppAccent.WALLPAPER_ID) else onRestorePreset() }
            )
        }
    }
    val hasPhoto = photoPath != null
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Background", modifier = Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
        Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            BackgroundChoice("Mist gradient", !hasPhoto, !importing, null, false, onClear, Modifier.weight(1f))
            BackgroundChoice(
                if (importing) "Updating…" else if (hasPhoto) "Change photo" else "Your photo",
                hasPhoto, !importing, thumbnail, true, onPick, Modifier.weight(1f)
            )
        }
    }
    if (hasPhoto) {
        ListPageCard {
            SettingsSwitchTile(
                title = "Match this photo", subtitle = "Uses your photo’s color",
                checked = accentId == AppearancePreferences.PHOTO_ACCENT_ID,
                onCheckedChange = if (!importing && thumbnail != null) {
                    { if (it) onAccent(AppearancePreferences.PHOTO_ACCENT_ID) else onRestorePreset() }
                } else null
            )
            ListCardDivider()
            Column(Modifier.padding(horizontal = 18.dp, vertical = 10.dp)) {
                val percent = "${(blur * 100).roundToInt()}%"
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Blur", style = MaterialTheme.typography.titleSmall, color = colors.onSurface)
                    Text(percent, style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
                }
                val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
                val reduced = ClassRecorderTheme.reducedMotion
                var touching by remember { mutableStateOf(false) }
                val grip by animateFloatAsState(
                    if (touching && !reduced) 1.14f else 1f,
                    tween(if (reduced) 0 else 150, easing = CubicBezierEasing(.2f, .8f, .2f, 1f)),
                    label = "blurThumbGrip"
                )
                Slider(
                    value = blur, onValueChange = onBlur, onValueChangeFinished = onBlurFinished,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).pointerInput(Unit) {
                        // Observe only: the stock slider still owns slop, focus, keys and value commits.
                        try {
                            awaitEachGesture {
                                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                touching = true
                                do {
                                    val event = awaitPointerEvent(PointerEventPass.Final)
                                } while (event.changes.any { it.pressed })
                                touching = false
                            }
                        } finally { touching = false }
                    }.semantics {
                        contentDescription = "Background blur"
                        stateDescription = percent
                    },
                    thumb = {
                        Box(Modifier.size(28.dp).graphicsLayer { scaleX = grip; scaleY = grip }
                            .shadow(3.dp, CircleShape).background(Color.White, CircleShape)
                            .border(1.dp, Color.Black.copy(alpha = .12f), CircleShape))
                    },
                    track = { state ->
                        Canvas(Modifier.fillMaxWidth().height(8.dp)) {
                            val y = size.height / 2
                            val start = Offset(if (rtl) size.width else 0f, y)
                            val end = Offset(if (rtl) 0f else size.width, y)
                            drawLine(colors.outlineVariant, start, end, size.height, cap = StrokeCap.Round)
                            drawLine(colors.primary, start, Offset(start.x + (end.x - start.x) * state.value, y), size.height, cap = StrokeCap.Round)
                        }
                    }
                )
            }
        }
    }
}

@Composable
private fun PresetSwatches(selected: String, onSelect: (String) -> Unit) {
    val choices = AppAccent.presets
    val labelStyle = MaterialTheme.typography.labelSmall
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val cellWidth = with(density) {
        maxOf(48.dp, choices.maxOf { measurer.measure(it.label, style = labelStyle,
            maxLines = 1, softWrap = false).size.width }.toDp() + 2.dp)
    }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 12.dp)) {
        val columns = swatchColumns(maxWidth.value, cellWidth.value, choices.size)
        Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            choices.chunked(columns).forEach { group -> PresetSwatchRow(group, selected, onSelect) }
        }
    }
}

internal fun swatchColumns(available: Float, cell: Float, count: Int): Int {
    val fits = (available / cell.coerceAtLeast(1f)).toInt().coerceIn(1, count)
    // Prefer equally full rows (e.g. 3+3 over 5+1).
    val rows = (count + fits - 1) / fits
    return (count + rows - 1) / rows
}

@Composable
private fun PresetSwatchRow(presets: List<AppAccent>, selected: String, onSelect: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val dark = ClassRecorderTheme.surfaces.darkTheme
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val select by rememberUpdatedState(onSelect)
    var finger by remember { mutableStateOf<Float?>(null) }
    // A continuous ring travels with the finger; only the selected preset is committed on lift.
    // Fractions are logical preset indices, independent of width, layout direction, and density.
    val selectedSlot = presets.indexOfFirst { it.id == selected }
    val reduced = ClassRecorderTheme.reducedMotion
    val target = finger ?: selectedSlot.toFloat().takeIf { it >= 0f }
    // Do not animate from a hidden ring (wallpaper/photo accent) when a preset is first chosen.
    val ring = if (target != null) {
        val settled by animateFloatAsState(target, tween(
            if (reduced || finger != null) 0 else 320, easing = CubicBezierEasing(.3f, 1.35f, .5f, 1f)
        ), label = "presetRing")
        finger ?: settled
    } else null
    val ringScale by animateFloatAsState(
        if (!reduced && finger != null) 1.12f else 1f, tween(if (reduced) 0 else 150),
        label = "presetRingGrip"
    )
    Row(Modifier.fillMaxWidth()
        .drawWithContent {
            drawContent()
            val slot = ring
            if (slot != null) {
                val f = (slot + .5f) / presets.size
                val center = Offset(size.width * if (rtl) 1f - f else f, 23.dp.toPx())
                drawCircle(colors.onSurface, 22.dp.toPx() * ringScale, center, style = Stroke(2.dp.toPx()))
            }
        }
        .pointerInput(presets, rtl) {
            fun slot(x: Float): Float {
                val fraction = (x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                return (((if (rtl) 1f - fraction else fraction) * presets.size) - .5f)
                    .coerceIn(0f, presets.lastIndex.toFloat())
            }
            detectHorizontalDragGestures(
                onDragStart = { finger = slot(it.x) },
                onDragEnd = { finger?.let { select(presets[it.roundToInt()].id) }; finger = null },
                onDragCancel = { finger = null }
            ) { change, _ -> change.consume(); finger = slot(change.position.x) }
        }) {
        presets.forEach { preset ->
            val color = preset.seedFor(dark)
            Column(Modifier.weight(1f).heightIn(min = 64.dp)
                .selectable(selected == preset.id, role = Role.RadioButton) { select(preset.id) },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(Modifier.size(46.dp).padding(5.dp).background(color, CircleShape))
                Text(preset.label, style = MaterialTheme.typography.labelSmall.copy(fontWeight = if (selected == preset.id) FontWeight.SemiBold else FontWeight.Normal), maxLines = 1,
                    overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, color = colors.onSurface)
            }
        }
    }
}

@Composable
private fun BackgroundChoice(
    title: String, selected: Boolean, enabled: Boolean, image: ImageBitmap?, photo: Boolean,
    onClick: () -> Unit, modifier: Modifier
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(16.dp)
    val dark = ClassRecorderTheme.surfaces.darkTheme
    val placeholder = photo && image == null
    val previewFill = if (dark) Color.White.copy(alpha = .08f) else colors.onSurface.copy(alpha = .055f)
    val previewLine = if (dark) Color.White.copy(alpha = .18f) else colors.onSurface.copy(alpha = .18f)
    Column(
        modifier.selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Original Mist Cards thumbnail: 132dp of miniature page, caption beneath, selection outside.
        Box(Modifier.fillMaxWidth().then(if (selected) Modifier.border(2.dp, colors.primary, RoundedCornerShape(20.dp)) else Modifier)
            .padding(4.dp)) {
            Box(Modifier.fillMaxWidth().height(132.dp).clip(shape)
                .then(if (placeholder) Modifier.background(previewFill).drawBehind {
                    val width = 1.5.dp.toPx()
                    drawRoundRect(previewLine, topLeft = Offset(width / 2, width / 2),
                        size = androidx.compose.ui.geometry.Size(size.width - width, size.height - width),
                        cornerRadius = CornerRadius(15.dp.toPx()), style = Stroke(width,
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx()))))
                } else Modifier.background(Brush.verticalGradient(listOf(
                    if (dark) Color(0xff232a38) else Color(0xffe6eefe),
                    if (dark) Color(0xff1b1c23) else Color(0xfff6f7fc)
                ))).drawBehind {
                    drawRect(Brush.radialGradient(listOf(colors.primary.copy(alpha = .18f), Color.Transparent),
                        center = Offset(size.width, 0f), radius = size.width.coerceAtLeast(1f)))
                }.border(1.dp, previewLine, shape)),
                contentAlignment = Alignment.Center
            ) {
                if (photo && image != null) {
                    Image(image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    Box(Modifier.fillMaxSize().background(if (dark) Color.Black.copy(alpha = .28f) else Color.White.copy(alpha = .32f)))
                }
                if (placeholder) Icon(DshIcons.Image, null, tint = colors.onSurfaceVariant, modifier = Modifier.size(24.dp))
                else Column(Modifier.fillMaxSize().padding(start = 14.dp, end = 14.dp, top = 16.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    val miniCard = if (dark) Color.White.copy(alpha = .15f) else Color.White.copy(alpha = .92f)
                    Box(Modifier.fillMaxWidth(.45f).height(8.dp).background(
                        if (dark) Color(0xff9a9ea9) else Color(0xff8a909c), RoundedCornerShape(5.dp)))
                    Spacer(Modifier.height(3.dp))
                    repeat(2) {
                        Box(Modifier.fillMaxWidth().height(14.dp).background(miniCard, RoundedCornerShape(5.dp)))
                    }
                    Spacer(Modifier.weight(1f))
                    Box(Modifier.align(Alignment.CenterHorizontally).fillMaxWidth(.44f).height(18.dp)
                        .background(ClassRecorderTheme.dshColors.danger, RoundedCornerShape(5.dp)))
                }
            }
        }
        Text(title, style = MaterialTheme.typography.bodyMedium.copy(
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal),
            color = if (selected) colors.onSurface else colors.onSurfaceVariant,
            textAlign = TextAlign.Center)
    }
}
