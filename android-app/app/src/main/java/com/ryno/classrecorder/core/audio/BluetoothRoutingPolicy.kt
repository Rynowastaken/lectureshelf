package com.ryno.classrecorder.core.audio

/**
 * Pure-Kotlin policy for Bluetooth SCO / BLE Audio routing decisions, API-level branching,
 * audio mode preservation, and idempotent cleanup tracking.
 */
sealed interface BtRoutingDecision {
    data object NoBluetoothRoutingNeeded : BtRoutingDecision
    data class UseCommunicationDeviceApi31(val targetDevice: AudioInputDevice) : BtRoutingDecision
    data class UseLegacyScoApi29To30(val targetDevice: AudioInputDevice) : BtRoutingDecision
    data class FallbackPermissionDenied(val targetDevice: AudioInputDevice) : BtRoutingDecision
    data class FallbackUnsupported(val targetDevice: AudioInputDevice, val reason: String) : BtRoutingDecision
}

enum class BtTransportKind {
    BLE_AUDIO,
    SCO
}

data class RecorderProfileSpec(
    val useVoiceCommunicationSource: Boolean,
    val useDefaultSource: Boolean,
    val bitRate: Int,
    val sampleRate: Int
)

object BluetoothRoutingPolicy {

    /**
     * Decides whether Bluetooth communication/SCO routing is needed for [targetDevice],
     * respecting SDK version and BLUETOOTH_CONNECT permission on Android 12+ (API 31+).
     */
    fun decideRouting(
        targetDevice: AudioInputDevice?,
        sdkInt: Int,
        hasBluetoothConnectPermission: Boolean,
        isScoAvailableOffCall: Boolean = true
    ): BtRoutingDecision {
        if (targetDevice == null || !targetDevice.category.isBluetooth) {
            return BtRoutingDecision.NoBluetoothRoutingNeeded
        }
        if (sdkInt >= AudioDeviceTypes.API_ANDROID_12) {
            if (!hasBluetoothConnectPermission) {
                return BtRoutingDecision.FallbackPermissionDenied(targetDevice)
            }
            return BtRoutingDecision.UseCommunicationDeviceApi31(targetDevice)
        }
        // API 29-30: BLE_HEADSET does not exist; only SCO is supported.
        if (targetDevice.deviceType == AudioDeviceTypes.TYPE_BLE_HEADSET) {
            return BtRoutingDecision.FallbackUnsupported(targetDevice, "Bluetooth LE Audio isn't supported on this Android version.")
        }
        if (!isScoAvailableOffCall) {
            return BtRoutingDecision.FallbackUnsupported(targetDevice, "Bluetooth headset microphone isn't available outside calls.")
        }
        return BtRoutingDecision.UseLegacyScoApi29To30(targetDevice)
    }

    /**
     * Returns the ordered MediaRecorder encoding ladder.
     * For non-Bluetooth / Auto: preserves the exact existing 44.1 kHz / 128 kbps -> 16 kHz / 64 kbps ladder.
     * For active Bluetooth BLE / SCO: prefers VOICE_COMMUNICATION at appropriate capture rates.
     */
    fun buildRecorderLadder(activeBtTransport: BtTransportKind?): List<RecorderProfileSpec> = when (activeBtTransport) {
        null -> listOf(
            RecorderProfileSpec(
                useVoiceCommunicationSource = false,
                useDefaultSource = false,
                bitRate = 128_000,
                sampleRate = 44_100
            ),
            RecorderProfileSpec(
                useVoiceCommunicationSource = false,
                useDefaultSource = true,
                bitRate = 64_000,
                sampleRate = 16_000
            )
        )
        BtTransportKind.BLE_AUDIO -> listOf(
            RecorderProfileSpec(
                useVoiceCommunicationSource = true,
                useDefaultSource = false,
                bitRate = 96_000,
                sampleRate = 32_000
            ),
            RecorderProfileSpec(
                useVoiceCommunicationSource = true,
                useDefaultSource = false,
                bitRate = 64_000,
                sampleRate = 16_000
            ),
            RecorderProfileSpec(
                useVoiceCommunicationSource = false,
                useDefaultSource = false,
                bitRate = 64_000,
                sampleRate = 16_000
            )
        )
        BtTransportKind.SCO -> listOf(
            RecorderProfileSpec(
                useVoiceCommunicationSource = true,
                useDefaultSource = false,
                bitRate = 64_000,
                sampleRate = 16_000
            ),
            RecorderProfileSpec(
                useVoiceCommunicationSource = false,
                useDefaultSource = false,
                bitRate = 64_000,
                sampleRate = 16_000
            ),
            RecorderProfileSpec(
                useVoiceCommunicationSource = false,
                useDefaultSource = true,
                bitRate = 64_000,
                sampleRate = 16_000
            )
        )
    }

    /**
     * Determines whether AudioManager.mode may be switched to MODE_IN_COMMUNICATION.
     * Never overrides an active cellular call (MODE_IN_CALL = 2) or ringtone (MODE_RINGTONE = 1).
     */
    fun canEnterCommunicationMode(currentAudioMode: Int): Boolean =
        currentAudioMode != AUDIO_MODE_RINGTONE && currentAudioMode != AUDIO_MODE_IN_CALL

    /**
     * Determines whether [savedMode] should be restored on cleanup.
     * Only restores if we previously changed mode and the system is still in MODE_IN_COMMUNICATION
     * (so an incoming call that moved the system to MODE_IN_CALL is never clobbered).
     */
    fun shouldRestoreAudioMode(savedMode: Int?, currentAudioMode: Int): Boolean =
        savedMode != null && currentAudioMode == AUDIO_MODE_IN_COMMUNICATION

    const val AUDIO_MODE_NORMAL = 0
    const val AUDIO_MODE_RINGTONE = 1
    const val AUDIO_MODE_IN_CALL = 2
    const val AUDIO_MODE_IN_COMMUNICATION = 3
}

/**
 * Pure-Kotlin idempotent cleanup tracker used by BluetoothAudioRouter and verified in unit tests.
 */
class BtRoutingCleanupTracker {
    var isActive: Boolean = false
        private set
    var savedAudioMode: Int? = null
        private set
    var activeTargetDeviceId: Int? = null
        private set

    fun markAcquired(targetDeviceId: Int, previousAudioMode: Int?) {
        isActive = true
        activeTargetDeviceId = targetDeviceId
        if (savedAudioMode == null && previousAudioMode != null) {
            savedAudioMode = previousAudioMode
        }
    }

    /**
     * Consumes active routing state atomically.
     * Returns (hadActiveRoute, modeToRestoreOrNull). Calling a second time is a strict no-op.
     */
    fun consumeForRelease(currentAudioMode: Int): Pair<Boolean, Int?> {
        val hadActive = isActive || savedAudioMode != null || activeTargetDeviceId != null
        val modeToRestore = if (BluetoothRoutingPolicy.shouldRestoreAudioMode(savedAudioMode, currentAudioMode)) {
            savedAudioMode
        } else {
            null
        }
        isActive = false
        savedAudioMode = null
        activeTargetDeviceId = null
        return hadActive to modeToRestore
    }
}
