package com.ryno.classrecorder.core.audio

import java.util.Locale

/**
 * Pure-Kotlin serialization for [AudioInputSelection] backed by a key-value map
 * (SharedPreferences in production, plain Map in unit tests).
 */
object MicrophonePreferencesSerializer {
    const val CURRENT_SCHEMA_VERSION = 1

    const val KEY_SCHEMA_VERSION = "schema_version"
    const val KEY_MODE = "mode"
    const val KEY_DEVICE_TYPE = "device_type"
    const val KEY_ADDRESS = "address"
    const val KEY_PRODUCT_NAME = "product_name"
    const val KEY_DISPLAY_NAME = "display_name"

    const val MODE_AUTO = "AUTO"
    const val MODE_SPECIFIC = "SPECIFIC"

    fun toMap(selection: AudioInputSelection): Map<String, Any> = when (selection) {
        AudioInputSelection.Auto -> mapOf(
            KEY_SCHEMA_VERSION to CURRENT_SCHEMA_VERSION,
            KEY_MODE to MODE_AUTO
        )
        is AudioInputSelection.Specific -> mapOf(
            KEY_SCHEMA_VERSION to CURRENT_SCHEMA_VERSION,
            KEY_MODE to MODE_SPECIFIC,
            KEY_DEVICE_TYPE to selection.descriptor.deviceType,
            KEY_ADDRESS to AudioInputClassifier.normalizeAddress(selection.descriptor.address),
            KEY_PRODUCT_NAME to AudioInputClassifier.normalizeProductName(selection.descriptor.productName),
            KEY_DISPLAY_NAME to selection.descriptor.displayName.trim()
        )
    }

    fun parseFromMap(values: Map<String, Any?>): AudioInputSelection {
        val schemaVersion = when (val rawVersion = values[KEY_SCHEMA_VERSION]) {
            is Int -> rawVersion
            is Number -> rawVersion.toInt()
            is String -> rawVersion.toIntOrNull()
            else -> null
        }
        if (schemaVersion != CURRENT_SCHEMA_VERSION) {
            return AudioInputSelection.Auto
        }

        val mode = (values[KEY_MODE] as? String)?.trim()?.uppercase(Locale.ROOT)
        if (mode != MODE_SPECIFIC) return AudioInputSelection.Auto

        val deviceType = when (val rawType = values[KEY_DEVICE_TYPE]) {
            is Int -> rawType
            is Number -> rawType.toInt()
            is String -> rawType.toIntOrNull() ?: AudioDeviceTypes.TYPE_UNKNOWN
            else -> AudioDeviceTypes.TYPE_UNKNOWN
        }
        if (deviceType !in AudioDeviceTypes.SUPPORTED_INPUT_TYPES) {
            return AudioInputSelection.Auto
        }

        val address = AudioInputClassifier.normalizeAddress(values[KEY_ADDRESS] as? String)
        val productName = AudioInputClassifier.normalizeProductName(values[KEY_PRODUCT_NAME] as? String)
        val displayName = (values[KEY_DISPLAY_NAME] as? String)?.trim().orEmpty()
            .ifBlank { productName }
            .ifBlank { fallbackDisplayNameForType(deviceType) }

        return AudioInputSelection.Specific(
            SavedMicDescriptor(
                deviceType = deviceType,
                address = address,
                productName = productName,
                displayName = displayName
            )
        )
    }

    private fun fallbackDisplayNameForType(deviceType: Int): String = when (deviceType) {
        AudioDeviceTypes.TYPE_BUILTIN_MIC -> "Built-in mic"
        AudioDeviceTypes.TYPE_WIRED_HEADSET -> "Wired headset"
        AudioDeviceTypes.TYPE_USB_DEVICE -> "USB microphone"
        AudioDeviceTypes.TYPE_USB_HEADSET -> "USB headset"
        AudioDeviceTypes.TYPE_BLE_HEADSET -> "Bluetooth LE headset"
        AudioDeviceTypes.TYPE_BLUETOOTH_SCO -> "Bluetooth headset"
        else -> "Saved microphone"
    }
}
