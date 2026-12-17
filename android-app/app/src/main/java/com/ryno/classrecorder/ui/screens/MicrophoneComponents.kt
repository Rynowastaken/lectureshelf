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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ryno.classrecorder.core.audio.ActiveMicState
import com.ryno.classrecorder.core.audio.AudioInputCategory
import com.ryno.classrecorder.core.audio.AudioInputDevice
import com.ryno.classrecorder.core.audio.AudioInputSelection
import com.ryno.classrecorder.core.audio.MicFallbackReason
import com.ryno.classrecorder.core.audio.MicUiSnapshot
import com.ryno.classrecorder.service.AndroidAudioInputMonitor
import com.ryno.classrecorder.ui.components.AppSheet
import com.ryno.classrecorder.ui.components.DshIcons
import com.ryno.classrecorder.ui.components.DshSecondaryButton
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
    modifier: Modifier = Modifier
) {
    val scheme = MaterialTheme.colorScheme
    val dsh = ClassRecorderTheme.dshColors
    val isDark = ClassRecorderTheme.surfaces.darkTheme

    val idleFallback = !isRecording && micState.activeState is ActiveMicState.FallbackToDefault
    val showWarn = (isRecording && isMicFallback) || idleFallback

    val pillBg = when {
        showWarn -> dsh.warning.copy(alpha = if (isDark) 0.20f else 0.12f)
        isDark -> Color.White.copy(alpha = 0.075f)
        else -> scheme.onSurface.copy(alpha = 0.055f)
    }

    val label = when {
        isRecording && isMicFallback -> {
            val active = activeMicLabel?.takeIf { it.isNotBlank() } ?: "Default"
            "$active (fallback)"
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

    val isExternalActiveRecording = isRecording && !isMicFallback &&
        (micState.activeState as? ActiveMicState.PreferredActive)?.device?.category?.isExternal == true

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
                    modifier = Modifier.size(15.dp)
                )
                else -> Icon(
                    imageVector = DshIcons.Mic,
                    contentDescription = null,
                    tint = scheme.onSurfaceVariant,
                    modifier = Modifier.size(15.dp)
                )
            }

            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = if (showWarn) dsh.warning else scheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )

            if (onClick != null) {
                Icon(
                    imageVector = DshIcons.ExpandMore,
                    contentDescription = null,
                    tint = if (showWarn) dsh.warning else dsh.textTertiary,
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

/**
 * Shared Mist Glass bottom sheet used by BOTH SettingsScreen and RecordScreen.
 * Registers a live AudioDeviceCallback while composed so plugging/unplugging devices
 * updates the list immediately without a manual refresh button.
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
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val dsh = ClassRecorderTheme.dshColors
    val haptics = LocalHapticFeedback.current

    DisposableEffect(context) {
        onRefreshDevices()
        val unregister = AndroidAudioInputMonitor.registerDeviceCallback(context) {
            onRefreshDevices()
        }
        onDispose { unregister() }
    }

    val externalDevices = remember(state.availableDevices) {
        state.availableDevices.filter { it.category.isExternal }
    }
    val builtInDevices = remember(state.availableDevices) {
        state.availableDevices.filter { !it.category.isExternal }
    }
    val defaultDeviceName = remember(state.availableDevices, state.activeState) {
        when (val active = state.activeState) {
            is ActiveMicState.SystemDefault -> active.predictedDevice?.displayName
            is ActiveMicState.FallbackToDefault -> active.fallbackDevice?.displayName
            is ActiveMicState.PreferredActive -> state.availableDevices
                .firstOrNull { !it.category.isExternal }?.displayName
        }
    }

    val needsBluetoothPermissionPrompt =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !state.hasBluetoothConnectPermission

    AppSheet(
        onDismiss = onDismiss,
        title = "Microphone"
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
        ) {
            // 1. Default / Automatic
            SheetGroup {
                val isDefaultSelected = state.isDefaultSelected
                ListPageRow(
                    title = "Default (automatic)",
                    subtitle = defaultDeviceName?.let { "Currently $it" }
                        ?: "System chooses best available input",
                    modifier = Modifier.semantics { selected = isDefaultSelected },
                    leading = { SettingsIcon(icon = DshIcons.AutoAwesome, tintSlot = 0) },
                    trailing = if (isDefaultSelected) {
                        {
                            Icon(
                                imageVector = DshIcons.Check,
                                contentDescription = "Selected",
                                tint = scheme.primary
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
                val unavailableSubtitle = when (state.fallbackReason) {
                    MicFallbackReason.BLUETOOTH_PERMISSION_DENIED ->
                        "Bluetooth permission needed · Using $fallbackTarget"
                    MicFallbackReason.AMBIGUOUS_MATCH ->
                        "Multiple matching devices · Using $fallbackTarget"
                    else ->
                        "Disconnected · Falling back to $fallbackTarget"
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
                                    tint = scheme.primary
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
                                "${device.detailLabel} · Bluetooth permission required"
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
                                        tint = scheme.primary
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
                SheetGroup(title = "Built-in") {
                    builtInDevices.forEachIndexed { idx, device ->
                        if (idx > 0) ListCardDivider(startIndent = 60.dp)
                        val isSelected = state.selectedAvailableDevice?.id == device.id
                        ListPageRow(
                            title = device.displayName,
                            subtitle = device.detailLabel.takeIf { it.isNotBlank() },
                            modifier = Modifier.semantics { selected = isSelected },
                            leading = { SettingsIcon(icon = DshIcons.Mic, tintSlot = 7) },
                            trailing = if (isSelected) {
                                {
                                    Icon(
                                        imageVector = DshIcons.Check,
                                        contentDescription = "Selected",
                                        tint = scheme.primary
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
                    message = "Connect a USB or Bluetooth mic, or check audio permission.",
                    compact = true
                )
            }

            // 5. Optional Android 12+ Bluetooth permission prompt
            if (needsBluetoothPermissionPrompt) {
                SheetGroup(title = "Bluetooth microphones") {
                    ListPageRow(
                        title = "Allow Bluetooth devices",
                        subtitle = "Needed on Android 12+ to route Bluetooth headsets",
                        leading = { SettingsIcon(icon = DshIcons.Bluetooth, tintSlot = 0) },
                        trailing = {
                            DshSecondaryButton(
                                label = "Allow",
                                onClick = onRequestBluetoothPermission,
                                minHeight = 36.dp
                            )
                        },
                        showChevron = false
                    )
                }
            }

            if (isRecording) {
                Text(
                    text = "Recording in progress. Changes apply to the next recording.",
                    style = MaterialTheme.typography.bodySmall,
                    color = dsh.textTertiary,
                    modifier = Modifier.padding(
                        start = AppSpace.sheetGutter + 8.dp,
                        end = AppSpace.sheetGutter + 8.dp,
                        top = 6.dp,
                        bottom = 2.dp
                    )
                )
            } else if (!hasMicPermission) {
                Text(
                    text = "Grant microphone access before starting a recording.",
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
