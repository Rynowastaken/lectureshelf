package com.ryno.classrecorder.core.audio

/**
 * Pure-Kotlin mirror of Android's [android.media.AudioDeviceInfo] TYPE_* integer constants.
 * Keeps domain classification, matching, and persistence 100% JVM-testable without android.jar.
 */
object AudioDeviceTypes {
    const val TYPE_UNKNOWN = 0
    const val TYPE_WIRED_HEADSET = 3
    const val TYPE_LINE_ANALOG = 5
    const val TYPE_LINE_DIGITAL = 6
    const val TYPE_BLUETOOTH_SCO = 7
    const val TYPE_BLUETOOTH_A2DP = 8
    const val TYPE_USB_DEVICE = 11
    const val TYPE_USB_ACCESSORY = 12
    const val TYPE_BUILTIN_MIC = 15
    const val TYPE_FM_TUNER = 16
    const val TYPE_TV_TUNER = 17
    const val TYPE_TELEPHONY = 18
    const val TYPE_AUX_LINE = 19
    const val TYPE_IP = 20
    const val TYPE_BUS = 21
    const val TYPE_USB_HEADSET = 22
    const val TYPE_HEARING_AID = 23
    const val TYPE_REMOTE_SUBMIX = 25
    const val TYPE_BLE_HEADSET = 26
    const val TYPE_ECHO_REFERENCE = 28

    /** API level where TYPE_BLE_HEADSET and setCommunicationDevice were introduced (Android 12 / S). */
    const val API_ANDROID_12 = 31

    /** Known microphone input types supported by LectureShelf's mic selector and persistence layer. */
    val SUPPORTED_INPUT_TYPES: Set<Int> = setOf(
        TYPE_BUILTIN_MIC,
        TYPE_WIRED_HEADSET,
        TYPE_USB_DEVICE,
        TYPE_USB_HEADSET,
        TYPE_BLUETOOTH_SCO,
        TYPE_BLE_HEADSET
    )
}

enum class AudioInputCategory(val sortOrder: Int) {
    USB_MIC(1),
    USB_HEADSET(2),
    WIRED_HEADSET(3),
    BLUETOOTH_LE(4),
    BLUETOOTH_SCO(5),
    BUILTIN_MIC(6);

    val isBluetooth: Boolean
        get() = this == BLUETOOTH_LE || this == BLUETOOTH_SCO

    val isExternal: Boolean
        get() = this != BUILTIN_MIC
}

enum class BuiltInMicPosition(
    val sortOrder: Int,
    val labelSuffix: String?,
    val subtitle: String
) {
    BOTTOM(0, "Bottom", "Primary microphone"),
    BACK(1, "Back", "Rear microphone"),
    TOP(2, "Top", "Top microphone"),
    FRONT(3, "Front", "Front microphone"),
    LEFT(4, "Left", "Left microphone"),
    RIGHT(5, "Right", "Right microphone"),
    UNKNOWN(6, null, "Internal microphone")
}

/**
 * Platform-neutral snapshot of an Android AudioDeviceInfo input endpoint.
 */
data class RawAudioInputDevice(
    val id: Int,
    val type: Int,
    val productName: String,
    val address: String,
    val isSource: Boolean = true
)

/**
 * Stable persisted identity for a user-selected microphone.
 * Deliberately excludes ephemeral AudioDeviceInfo.id values that change across reboots/reconnects.
 */
data class SavedMicDescriptor(
    val deviceType: Int,
    val address: String,
    val productName: String,
    val displayName: String
) {
    val isBluetooth: Boolean
        get() = deviceType == AudioDeviceTypes.TYPE_BLUETOOTH_SCO ||
            deviceType == AudioDeviceTypes.TYPE_BLE_HEADSET
}

sealed interface AudioInputSelection {
    data object Auto : AudioInputSelection
    data class Specific(val descriptor: SavedMicDescriptor) : AudioInputSelection
}

/**
 * Normalized, deduplicated, human-readable input device shown in picker UIs.
 */
data class AudioInputDevice(
    val id: Int,
    val aliasIds: Set<Int> = setOf(id),
    val deviceType: Int,
    val category: AudioInputCategory,
    val displayName: String,
    val detailLabel: String,
    val descriptor: SavedMicDescriptor
) {
    fun matchesDeviceId(deviceId: Int): Boolean = deviceId == id || deviceId in aliasIds
}

enum class MatchConfidence {
    EXACT_ADDRESS,
    TYPE_AND_PRODUCT_NAME,
    UNIQUE_ANALOG_TYPE
}

enum class MicFallbackReason {
    UNAVAILABLE_BEFORE_START,
    AMBIGUOUS_MATCH,
    DISCONNECTED_MID_RECORDING,
    DISCONNECTED_WHILE_PAUSED,
    BLUETOOTH_PERMISSION_DENIED,
    ROUTING_FAILED
}

sealed interface MicMatchResult {
    data object Auto : MicMatchResult
    data class Matched(
        val saved: SavedMicDescriptor,
        val device: AudioInputDevice,
        val confidence: MatchConfidence
    ) : MicMatchResult
    data class FallbackToDefault(
        val saved: SavedMicDescriptor,
        val reason: MicFallbackReason
    ) : MicMatchResult
}

/**
 * Unified active-mic state surfaced to both Settings and RecordScreen.
 * Distinguishes what the user selected from what is actually active when fallback occurs.
 */
sealed interface ActiveMicState {
    val activeLabel: String

    data class SystemDefault(
        val predictedDevice: AudioInputDevice? = null
    ) : ActiveMicState {
        override val activeLabel: String
            get() = predictedDevice?.displayName ?: "Built-in mic"
    }

    data class PreferredActive(
        val device: AudioInputDevice
    ) : ActiveMicState {
        override val activeLabel: String
            get() = device.displayName
    }

    data class FallbackToDefault(
        val savedName: String,
        val fallbackDevice: AudioInputDevice? = null,
        val reason: MicFallbackReason,
        val latchedForCurrentTake: Boolean = false,
        val preferredReconnectedWhileLatched: Boolean = false
    ) : ActiveMicState {
        override val activeLabel: String
            get() = fallbackDevice?.displayName ?: "Default"
    }
}

/**
 * Immutable UI state stored inside MainUiState (updated only on device/selection/permission changes,
 * never at 30 fps amplitude tick rate).
 */
data class MicUiSnapshot(
    val selection: AudioInputSelection = AudioInputSelection.Auto,
    val availableDevices: List<AudioInputDevice> = emptyList(),
    val activeState: ActiveMicState = ActiveMicState.SystemDefault(null),
    val hasBluetoothConnectPermission: Boolean = true
) {
    val isDefaultSelected: Boolean
        get() = selection is AudioInputSelection.Auto

    val selectedAvailableDevice: AudioInputDevice?
        get() = when (val active = activeState) {
            is ActiveMicState.PreferredActive -> active.device
            else -> null
        }

    val savedUnavailableDescriptor: SavedMicDescriptor?
        get() = when (val sel = selection) {
            AudioInputSelection.Auto -> null
            is AudioInputSelection.Specific -> {
                val active = activeState as? ActiveMicState.FallbackToDefault
                if (active != null &&
                    active.reason != MicFallbackReason.BLUETOOTH_PERMISSION_DENIED &&
                    active.reason != MicFallbackReason.AMBIGUOUS_MATCH
                ) {
                    sel.descriptor
                } else {
                    null
                }
            }
        }

    val fallbackReason: MicFallbackReason?
        get() = (activeState as? ActiveMicState.FallbackToDefault)?.reason
}
