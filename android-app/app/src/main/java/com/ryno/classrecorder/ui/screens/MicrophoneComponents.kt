package com.ryno.classrecorder.ui.screens

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ryno.classrecorder.core.audio.ActiveMicState
import com.ryno.classrecorder.core.audio.AudioInputCategory
import com.ryno.classrecorder.core.audio.AudioInputDevice
import com.ryno.classrecorder.core.audio.AudioInputMatcher
import com.ryno.classrecorder.core.audio.MicFallbackReason
import com.ryno.classrecorder.core.audio.MicUiSnapshot
import com.ryno.classrecorder.ui.components.AppSheet
import com.ryno.classrecorder.ui.components.DshIcons
import com.ryno.classrecorder.ui.components.EmptyView
import com.ryno.classrecorder.ui.components.ListCardDivider
import com.ryno.classrecorder.ui.components.ListPageRow
import com.ryno.classrecorder.ui.components.SettingsIcon
import com.ryno.classrecorder.ui.components.SheetGroup
import com.ryno.classrecorder.ui.components.StatusDot
import com.ryno.classrecorder.ui.theme.AppSpace
import com.ryno.classrecorder.ui.theme.ClassRecorderTheme
import com.ryno.classrecorder.ui.theme.StatusTone

fun iconForMicCategory(category: AudioInputCategory): ImageVector = when (category) {
    AudioInputCategory.USB_MIC -> DshIcons.Usb
    AudioInputCategory.USB_HEADSET -> DshIcons.HeadsetMic
    AudioInputCategory.WIRED_HEADSET -> DshIcons.HeadsetMic
    AudioInputCategory.BLUETOOTH_LE,
    AudioInputCategory.BLUETOOTH_SCO -> DshIcons.Bluetooth
    AudioInputCategory.BUILTIN_MIC -> DshIcons.Mic
}

fun tintSlotForMicCategory(category: AudioInputCategory): Int = when (category) {
    AudioInputCategory.USB_MIC,
    AudioInputCategory.USB_HEADSET -> 6
    AudioInputCategory.WIRED_HEADSET -> 1
    AudioInputCategory.BLUETOOTH_LE,
    AudioInputCategory.BLUETOOTH_SCO -> 0
    AudioInputCategory.BUILTIN_MIC -> 7
}

/**
 * Compact stage pill placed inside CaptureStageCard between stageCaption and LiveRecordingWaveform.
 * - Idle: interactive trigger opening [MicrophonePickerSheet].
 * - Recording/Paused: read-only live routing/fallback indicator.
 */
@Composable
fun MicrophoneStatusChip(
    micState: MicUiSnapshot,
    isRecording: Boolean,
    activeMicLabel: String?,
    isMicFallback: Boolean,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    isExternalActiveMic: Boolean? = null
) {
    val scheme = MaterialTheme.colorScheme
    val dsh = ClassRecorderTheme.dshColors
    val isDark = ClassRecorderTheme.surfaces.darkTheme

    val idleFallback = !isRecording && micState.activeState is ActiveMicState.FallbackToDefault
    val showWarn = (isRecording && isMicFallback) || idleFallback
    val warnFg = if (isDark) dsh.onWarningContainer else dsh.warning

    val pillBg = when {
        showWarn -> dsh.warning.copy(alpha = if (isDark) 0.20f else 0.12f)
        else -> scheme.onSurface.copy(alpha = if (isDark) 0.085f else 0.055f)
    }

    val label = when {
        isRecording && isMicFallback -> {
            val active = activeMicLabel?.takeIf { it.isNotBlank() } ?: "Default"
            "$active (default mic)"
        }
        isRecording -> activeMicLabel?.takeIf { it.isNotBlank() } ?: micState.activeState.activeLabel
        else -> when (val active = micState.activeState) {
            is ActiveMicState.SystemDefault -> "Default · ${active.activeLabel}"
            is ActiveMicState.PreferredActive -> active.device.displayName
            is ActiveMicState.FallbackToDefault -> "${active.savedName} · Using ${active.activeLabel}"
        }
    }

    val leadingIcon: ImageVector? = when {
        showWarn -> null
        isRecording -> null
        micState.activeState is ActiveMicState.PreferredActive ->
            iconForMicCategory((micState.activeState as ActiveMicState.PreferredActive).device.category)
        else -> DshIcons.Mic
    }

    val isExternalActiveRecording = isRecording && !isMicFallback && (
        isExternalActiveMic
            ?: ((micState.activeState as? ActiveMicState.PreferredActive)?.device?.category?.isExternal == true)
    )

    val contentRow: @Composable () -> Unit = {
        Row(
            modifier = Modifier
                .widthIn(max = 280.dp)
                .defaultMinSize(minHeight = 32.dp)
                .clip(CircleShape)
                .background(pillBg)
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            when {
                showWarn -> StatusDot(tone = StatusTone.Warn, size = 6.dp)
                isExternalActiveRecording -> StatusDot(tone = StatusTone.Ok, size = 6.dp)
                leadingIcon != null -> Icon(
                    imageVector = leadingIcon,
                    contentDescription = null,
                    tint = scheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp)
                )
                else -> Icon(
                    imageVector = DshIcons.Mic,
                    contentDescription = null,
                    tint = scheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp)
                )
            }

            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = if (showWarn) warnFg else scheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )

            if (onClick != null) {
                Icon(
                    imageVector = DshIcons.ExpandMore,
                    contentDescription = null,
                    tint = if (showWarn) warnFg else dsh.textTertiary,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }

    if (onClick != null) {
        Box(
            modifier = modifier
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                .clip(CircleShape)
                .clickable(
                    role = Role.Button,
                    onClickLabel = "Choose microphone",
                    onClick = onClick
                ),
            contentAlignment = Alignment.Center
        ) {
            contentRow()
        }
    } else {
        Box(
            modifier = modifier.defaultMinSize(minHeight = 36.dp),
            contentAlignment = Alignment.Center
        ) {
            contentRow()
        }
    }
}

/** Selectors change a saved preference. Never infer the current route from it. */
internal fun microphonePickerContext(isRecording: Boolean, activeRecordingMic: String?): Pair<String, String?> {
    if (!isRecording) return "Microphone" to null
    val name = activeRecordingMic?.trim()?.takeIf { it.isNotEmpty() }
    return "Mic for next recording" to (name?.let { "This recording keeps using $it." }
        ?: "The microphone for this recording won't change.")
}

/**
 * Shared input preference sheet. In an active or paused take, make the selection's
 * scope visible before the first option. Selection never reroutes a live recorder.
 */
@Composable
fun MicrophonePickerSheet(
    state: MicUiSnapshot,
    isRecording: Boolean,
    hasMicPermission: Boolean,
    onSelectAuto: () -> Unit,
    onSelectDevice: (AudioInputDevice) -> Unit,
    onRequestBluetoothPermission: () -> Unit,
    onRefreshDevices: () -> Unit,
    onDismiss: () -> Unit,
    activeRecordingMic: String? = null
) {
    val scheme = MaterialTheme.colorScheme
    val dsh = ClassRecorderTheme.dshColors
    val haptics = LocalHapticFeedback.current

    val currentRefresh by rememberUpdatedState(onRefreshDevices)
    LaunchedEffect(Unit) { currentRefresh() }

    val externalDevices = remember(state.availableDevices) {
        state.availableDevices.filter { it.category.isExternal }
    }
    val builtInDevices = remember(state.availableDevices) {
        state.availableDevices.filter { !it.category.isExternal }
    }
    val defaultDeviceName = remember(state.availableDevices, state.hasBluetoothConnectPermission) {
        AudioInputMatcher.predictSystemDefault(
            state.availableDevices,
            excludeBluetooth = !state.hasBluetoothConnectPermission
        )?.displayName
    }

    val needsBluetoothPermissionPrompt =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !state.hasBluetoothConnectPermission

    val (pickerTitle, currentInputHint) = microphonePickerContext(isRecording, activeRecordingMic)
    AppSheet(
        onDismiss = onDismiss,
        title = pickerTitle
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
        ) {
            currentInputHint?.let { hint ->
                Text(
                    text = hint,
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = AppSpace.sheetGutter, end = AppSpace.sheetGutter, bottom = 10.dp)
                )
            }
            // 1. Default · Automatic
            SheetGroup {
                val isDefaultSelected = state.isDefaultSelected
                ListPageRow(
                    title = "Device default",
                    subtitle = defaultDeviceName?.let { "Default input: $it" }
                        ?: "Uses your device's default mic",
                    modifier = Modifier.semantics { selected = isDefaultSelected },
                    leading = { SettingsIcon(icon = DshIcons.AutoAwesome, tintSlot = 0) },
                    trailing = if (isDefaultSelected) {
                        {
                            Icon(
                                imageVector = DshIcons.Check,
                                contentDescription = "Selected",
                                tint = scheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    } else null,
                    showChevron = false,
                    onClick = {
                        if (!isDefaultSelected) {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSelectAuto()
                        }
                        onDismiss()
                    }
                )
            }

            // 2. Saved but currently unavailable or permission-blocked device
            val unavailable = state.savedUnavailableDescriptor
            if (unavailable != null) {
                val fallbackTarget = defaultDeviceName ?: "default"
                val fallbackLabel = if (isRecording) "Next recording: $fallbackTarget" else "Using $fallbackTarget"
                val unavailableSubtitle = when (state.fallbackReason) {
                    MicFallbackReason.BLUETOOTH_PERMISSION_DENIED ->
                        "$fallbackLabel · Bluetooth access needed"
                    MicFallbackReason.AMBIGUOUS_MATCH ->
                        "Multiple devices match · $fallbackLabel"
                    else ->
                        "Disconnected · $fallbackLabel"
                }
                SheetGroup(title = "Unavailable") {
                    ListPageRow(
                        title = unavailable.displayName,
                        subtitle = unavailableSubtitle,
                        modifier = Modifier.semantics { selected = true },
                        leading = { SettingsIcon(icon = DshIcons.MicOff, tintSlot = 4) },
                        trailing = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                StatusDot(tone = StatusTone.Warn, size = 7.dp)
                                Icon(
                                    imageVector = DshIcons.Check,
                                    contentDescription = "Selected",
                                    tint = scheme.primary,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        },
                        showChevron = false,
                        onClick = onDismiss
                    )
                }
            }

            // 3. External inputs (USB / Wired / Bluetooth)
            if (externalDevices.isNotEmpty()) {
                SheetGroup(title = "External") {
                    externalDevices.forEachIndexed { idx, device ->
                        if (idx > 0) ListCardDivider(startIndent = 60.dp)
                        val isSelected = state.selectedAvailableDevice?.id == device.id
                        val btPermBlocked = device.category.isBluetooth && needsBluetoothPermissionPrompt
                        ListPageRow(
                            title = device.displayName,
                            subtitle = if (btPermBlocked) {
                                "${device.detailLabel} · Bluetooth access needed"
                            } else {
                                device.detailLabel
                            },
                            modifier = Modifier.semantics { selected = isSelected },
                            leading = {
                                SettingsIcon(
                                    icon = iconForMicCategory(device.category),
                                    tintSlot = tintSlotForMicCategory(device.category)
                                )
                            },
                            trailing = if (isSelected) {
                                {
                                    Icon(
                                        imageVector = DshIcons.Check,
                                        contentDescription = "Selected",
                                        tint = scheme.primary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            } else null,
                            showChevron = false,
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onSelectDevice(device)
                                if (btPermBlocked) {
                                    onRequestBluetoothPermission()
                                }
                                onDismiss()
                            }
                        )
                    }
                }
            }

            // 4. Built-in inputs
            if (builtInDevices.isNotEmpty()) {
                SheetGroup(title = if (builtInDevices.size > 1 || externalDevices.isNotEmpty()) "Built-in" else null) {
                    builtInDevices.forEachIndexed { idx, device ->
                        if (idx > 0) ListCardDivider(startIndent = 60.dp)
                        val isSelected = state.selectedAvailableDevice?.id == device.id
                        ListPageRow(
                            title = device.displayName,
                            subtitle = device.detailLabel.takeIf { it.isNotBlank() && (builtInDevices.size > 1 || !it.equals("Built-in microphone", ignoreCase = true)) },
                            modifier = Modifier.semantics { selected = isSelected },
                            leading = { SettingsIcon(icon = DshIcons.Mic, tintSlot = 7) },
                            trailing = if (isSelected) {
                                {
                                    Icon(
                                        imageVector = DshIcons.Check,
                                        contentDescription = "Selected",
                                        tint = scheme.primary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            } else null,
                            showChevron = false,
                            onClick = {
                                if (!isSelected) {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onSelectDevice(device)
                                }
                                onDismiss()
                            }
                        )
                    }
                }
            } else if (externalDevices.isEmpty() && unavailable == null) {
                EmptyView(
                    icon = DshIcons.MicOff,
                    title = "No microphones detected",
                    message = "Connect a USB or Bluetooth mic, or allow microphone access.",
                    compact = true
                )
            }

            // 5. Optional Android 12+ Bluetooth permission prompt
            if (needsBluetoothPermissionPrompt) {
                SheetGroup {
                    ListPageRow(
                        title = "Allow Bluetooth",
                        subtitle = "Detect and use Bluetooth mics.",
                        leading = { SettingsIcon(icon = DshIcons.Bluetooth, tintSlot = 0) },
                        onClick = onRequestBluetoothPermission
                    )
                }
            }

            if (!isRecording && !hasMicPermission) {
                Text(
                    text = "Allow microphone access to record.",
                    style = MaterialTheme.typography.bodySmall,
                    color = dsh.textTertiary,
                    modifier = Modifier.padding(
                        start = AppSpace.sheetGutter + 8.dp,
                        end = AppSpace.sheetGutter + 8.dp,
                        top = 6.dp,
                        bottom = 2.dp
                    )
                )
            }
        }
    }
}
