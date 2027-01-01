package com.ryno.classrecorder.ui.components

import android.os.Build
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogWindowProvider
import com.ryno.classrecorder.ui.theme.AppShape
import com.ryno.classrecorder.ui.theme.AppSpace
import com.ryno.classrecorder.ui.theme.ClassRecorderTheme
import com.ryno.classrecorder.ui.theme.GlassTier
import com.ryno.classrecorder.ui.theme.tabular
import kotlin.math.roundToInt

/**
 * Unified modal bottom sheet ported from DSH Go's app_sheet.dart.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppSheet(
    onDismiss: () -> Unit,
    title: String? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val surfaces = ClassRecorderTheme.surfaces
    val reduced = ClassRecorderTheme.reducedMotion
    val density = LocalDensity.current
    val sheetStyle = surfaces.sheet

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onSurface,
        scrimColor = surfaces.scrim,
        tonalElevation = 0.dp,
        dragHandle = null,
        contentWindowInsets = { WindowInsets(0) }
    ) {
        val view = LocalView.current
        var windowBlurReady by remember { mutableStateOf(false) }

        LaunchedEffect(view, surfaces.blurEnabled, reduced, sheetStyle.blurs, sheetStyle.blurSigma) {
            val dialogWindow = (view.parent as? DialogWindowProvider)?.window
            if (dialogWindow != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                dialogWindow.isNavigationBarContrastEnforced = false
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && surfaces.blurEnabled && !reduced && sheetStyle.blurs) {
                val blurPx = with(density) { sheetStyle.blurSigma.dp.toPx().roundToInt() }
                val wm = view.context.getSystemService(WindowManager::class.java)
                val crossBlurSupported = wm?.isCrossWindowBlurEnabled == true
                if (dialogWindow != null && crossBlurSupported) {
                    dialogWindow.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                    dialogWindow.attributes = dialogWindow.attributes.apply {
                        blurBehindRadius = blurPx
                    }
                    runCatching { dialogWindow.setBackgroundBlurRadius(blurPx) }
                    windowBlurReady = true
                } else {
                    windowBlurReady = false
                }
            } else {
                if (dialogWindow != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    dialogWindow.clearFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                    runCatching { dialogWindow.setBackgroundBlurRadius(0) }
                }
                windowBlurReady = false
            }
        }

        // Material anchors the sheet from its measured height. Keep that measurement
        // independent of the offset/insets consumed by the moving sheet: otherwise
        // relayout can change the expanded anchor again even when the sheet is idle.
        val topInset = with(density) { WindowInsets.statusBars.getTop(this).toDp() }
        // ModalBottomSheet already reduces its available space for the IME.
        // Adding the keyboard height here again leaves a second keyboard-sized
        // empty area inside the sheet. Preserve the stable navigation-bar inset
        // when the IME is hidden without feeding animated sheet offsets back in.
        val bottomInset = with(density) {
            if (WindowInsets.ime.getBottom(this) > 0) 0.dp
            else WindowInsets.navigationBars.getBottom(this).toDp()
        }
        val maxSheetHeight = (LocalConfiguration.current.screenHeightDp.dp - topInset).coerceAtLeast(1.dp)
        CompositionLocalProvider(LocalWindowBlurActive provides windowBlurReady) {
            GlassSurface(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = maxSheetHeight),
                tier = GlassTier.Sheet,
                shape = AppShape.sheetTop
            ) {
                BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                    val (startInset, endInset) = rememberSafeSideInsets(maxWidth)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = startInset, end = endInset, bottom = bottomInset + 16.dp)
                    ) {
                        SheetDragHandle(onDismiss = onDismiss)
                        if (!title.isNullOrBlank()) {
                            SheetHeader(title = title)
                        }
                        content()
                    }
                }
            }
        }
    }
}

/**
 * Mist Glass confirmation sheet replacing stock Material AlertDialogs for destructive actions.
 */
@Composable
fun DshConfirmSheet(
    title: String,
    message: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    danger: Boolean = true,
    cancelLabel: String = "Cancel"
) {
    val dsh = ClassRecorderTheme.dshColors
    AppSheet(
        onDismiss = onDismiss,
        title = title
    ) {
        Column(
            // In landscape, split-screen or large text the warning may fill the
            // remaining sheet height. Keep Cancel and Confirm reachable.
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = AppSpace.sheetGutter),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp, lineHeight = 21.sp),
                color = dsh.textTertiary
            )
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val density = LocalDensity.current
                val measurer = rememberTextMeasurer()
                val labelStyle = MaterialTheme.typography.labelLarge.tabular()
                val gap = 10.dp
                val cancelWidth = measurer.measure(cancelLabel, style = labelStyle, maxLines = 1, softWrap = false).size.width +
                    with(density) { 36.dp.toPx() }
                val confirmWidth = measurer.measure(confirmLabel, style = labelStyle, maxLines = 1, softWrap = false).size.width +
                    with(density) { 40.dp.toPx() }
                val fitsInRow = confirmActionsFitInRow(
                    availableWidth = with(density) { maxWidth.toPx() },
                    gap = with(density) { gap.toPx() },
                    cancelWidth = cancelWidth,
                    confirmWidth = confirmWidth
                )
                if (fitsInRow) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                        DshSecondaryButton(cancelLabel, onDismiss, Modifier.weight(1f))
                        DshPrimaryButton(confirmLabel, onConfirm, Modifier.weight(1f), danger = danger)
                    }
                } else {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(gap)) {
                        DshSecondaryButton(cancelLabel, onDismiss, Modifier.fillMaxWidth(), labelMaxLines = 2)
                        DshPrimaryButton(confirmLabel, onConfirm, Modifier.fillMaxWidth(), danger = danger, labelMaxLines = 2)
                    }
                }
            }
            Spacer(Modifier.height(2.dp))
        }
    }
}

/** Equal-width actions retain their full labels whenever the row fits. */
internal fun confirmActionsFitInRow(
    availableWidth: Float,
    gap: Float,
    cancelWidth: Float,
    confirmWidth: Float
): Boolean = (availableWidth - gap) / 2f >= maxOf(cancelWidth, confirmWidth)

@Composable
private fun SheetDragHandle(onDismiss: () -> Unit) {
    val handleColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(24.dp)
            .semantics { contentDescription = "Close sheet" }
            .clickable(
                role = Role.Button,
                onClickLabel = "Close sheet",
                onClick = onDismiss
            ),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(width = 36.dp, height = 4.dp)
                .clip(CircleShape)
                .background(handleColor)
        )
    }
}

@Composable
private fun SheetHeader(title: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = AppSpace.sheetGutter,
                end = AppSpace.sheetGutter,
                bottom = 12.dp
            ),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge.copy(fontSize = 21.sp, lineHeight = 26.sp),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .semantics { heading() }
        )
    }
}

/**
 * Grouped card container inside an [AppSheet] (20dp horizontal sheet gutter,
 * Card-tier glass with 20dp corners).
 */
@Composable
fun SheetGroup(
    title: String? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val dsh = ClassRecorderTheme.dshColors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = AppSpace.sheetGutter, vertical = 6.dp)
    ) {
        if (!title.isNullOrBlank()) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge.tabular(),
                color = dsh.textTertiary,
                modifier = Modifier
                    .padding(start = 8.dp, end = 8.dp, bottom = 8.dp)
                    .semantics { heading() }
            )
        }
        GlassSurface(
            modifier = Modifier.fillMaxWidth(),
            tier = GlassTier.Card,
            shape = AppShape.radiusLg
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                content = content
            )
        }
    }
}
