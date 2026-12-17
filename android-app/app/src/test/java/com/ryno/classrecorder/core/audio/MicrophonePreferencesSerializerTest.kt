package com.ryno.classrecorder.core.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class MicrophonePreferencesSerializerTest {

    @Test
    fun emptyOrUnknownMapDefaultsToAuto() {
        assertEquals(AudioInputSelection.Auto, MicrophonePreferencesSerializer.parseFromMap(emptyMap()))
        assertEquals(
            AudioInputSelection.Auto,
            MicrophonePreferencesSerializer.parseFromMap(mapOf("mode" to "BOGUS"))
        )
    }

    @Test
    fun specificWithInvalidDeviceTypeFallsBackToAuto() {
        val corrupt = mapOf(
            MicrophonePreferencesSerializer.KEY_SCHEMA_VERSION to MicrophonePreferencesSerializer.CURRENT_SCHEMA_VERSION,
            MicrophonePreferencesSerializer.KEY_MODE to MicrophonePreferencesSerializer.MODE_SPECIFIC,
            MicrophonePreferencesSerializer.KEY_DEVICE_TYPE to 0,
            MicrophonePreferencesSerializer.KEY_DISPLAY_NAME to "Broken"
        )
        assertEquals(AudioInputSelection.Auto, MicrophonePreferencesSerializer.parseFromMap(corrupt))

        val negative = mapOf(
            MicrophonePreferencesSerializer.KEY_SCHEMA_VERSION to MicrophonePreferencesSerializer.CURRENT_SCHEMA_VERSION,
            MicrophonePreferencesSerializer.KEY_MODE to MicrophonePreferencesSerializer.MODE_SPECIFIC,
            MicrophonePreferencesSerializer.KEY_DEVICE_TYPE to -5
        )
        assertEquals(AudioInputSelection.Auto, MicrophonePreferencesSerializer.parseFromMap(negative))

        val unsupportedA2dp = mapOf(
            MicrophonePreferencesSerializer.KEY_SCHEMA_VERSION to MicrophonePreferencesSerializer.CURRENT_SCHEMA_VERSION,
            MicrophonePreferencesSerializer.KEY_MODE to MicrophonePreferencesSerializer.MODE_SPECIFIC,
            MicrophonePreferencesSerializer.KEY_DEVICE_TYPE to AudioDeviceTypes.TYPE_BLUETOOTH_A2DP
        )
        assertEquals(AudioInputSelection.Auto, MicrophonePreferencesSerializer.parseFromMap(unsupportedA2dp))

        val unsupportedUnknownId = mapOf(
            MicrophonePreferencesSerializer.KEY_SCHEMA_VERSION to MicrophonePreferencesSerializer.CURRENT_SCHEMA_VERSION,
            MicrophonePreferencesSerializer.KEY_MODE to MicrophonePreferencesSerializer.MODE_SPECIFIC,
            MicrophonePreferencesSerializer.KEY_DEVICE_TYPE to 999
        )
        assertEquals(AudioInputSelection.Auto, MicrophonePreferencesSerializer.parseFromMap(unsupportedUnknownId))
    }

    @Test
    fun invalidOrMissingSchemaVersionFallsBackToAuto() {
        val futureVersion = mapOf(
            MicrophonePreferencesSerializer.KEY_SCHEMA_VERSION to 2,
            MicrophonePreferencesSerializer.KEY_MODE to MicrophonePreferencesSerializer.MODE_SPECIFIC,
            MicrophonePreferencesSerializer.KEY_DEVICE_TYPE to AudioDeviceTypes.TYPE_USB_DEVICE,
            MicrophonePreferencesSerializer.KEY_DISPLAY_NAME to "Rode NT-USB"
        )
        assertEquals(AudioInputSelection.Auto, MicrophonePreferencesSerializer.parseFromMap(futureVersion))

        val badVersionString = mapOf(
            MicrophonePreferencesSerializer.KEY_SCHEMA_VERSION to "v1",
            MicrophonePreferencesSerializer.KEY_MODE to MicrophonePreferencesSerializer.MODE_SPECIFIC,
            MicrophonePreferencesSerializer.KEY_DEVICE_TYPE to AudioDeviceTypes.TYPE_USB_DEVICE
        )
        assertEquals(AudioInputSelection.Auto, MicrophonePreferencesSerializer.parseFromMap(badVersionString))

        val missingVersion = mapOf(
            MicrophonePreferencesSerializer.KEY_MODE to MicrophonePreferencesSerializer.MODE_SPECIFIC,
            MicrophonePreferencesSerializer.KEY_DEVICE_TYPE to AudioDeviceTypes.TYPE_USB_DEVICE,
            MicrophonePreferencesSerializer.KEY_DISPLAY_NAME to "Rode NT-USB"
        )
        assertEquals(AudioInputSelection.Auto, MicrophonePreferencesSerializer.parseFromMap(missingVersion))
    }

    @Test
    fun parsesSpecificModeCorrectlyUnderTurkishLocale() {
        val previousLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale("tr", "TR"))
            val map = mapOf(
                MicrophonePreferencesSerializer.KEY_SCHEMA_VERSION to MicrophonePreferencesSerializer.CURRENT_SCHEMA_VERSION,
                MicrophonePreferencesSerializer.KEY_MODE to "specific",
                MicrophonePreferencesSerializer.KEY_DEVICE_TYPE to AudioDeviceTypes.TYPE_USB_DEVICE,
                MicrophonePreferencesSerializer.KEY_ADDRESS to "card=1;device=0",
                MicrophonePreferencesSerializer.KEY_PRODUCT_NAME to "Shure MV7",
                MicrophonePreferencesSerializer.KEY_DISPLAY_NAME to "Shure MV7"
            )
            val decoded = MicrophonePreferencesSerializer.parseFromMap(map)
            assertTrue(decoded is AudioInputSelection.Specific)
            assertEquals("Shure MV7", (decoded as AudioInputSelection.Specific).descriptor.displayName)
        } finally {
            Locale.setDefault(previousLocale)
        }
    }

    @Test
    fun roundTripsAutoAndSpecificWithUnicodeAndSpecialCharacters() {
        val autoMap = MicrophonePreferencesSerializer.toMap(AudioInputSelection.Auto)
        assertEquals(AudioInputSelection.Auto, MicrophonePreferencesSerializer.parseFromMap(autoMap))

        val descriptor = SavedMicDescriptor(
            deviceType = AudioDeviceTypes.TYPE_USB_DEVICE,
            address = "card=2;device=0",
            productName = "鐵三角 AT2020USB-X | Studio",
            displayName = "鐵三角 AT2020USB-X | Studio"
        )
        val specific = AudioInputSelection.Specific(descriptor)
        val encoded = MicrophonePreferencesSerializer.toMap(specific)
        val decoded = MicrophonePreferencesSerializer.parseFromMap(encoded)

        assertTrue(decoded is AudioInputSelection.Specific)
        assertEquals(descriptor, (decoded as AudioInputSelection.Specific).descriptor)
    }

    @Test
    fun normalizesBluetoothMacAndPlaceholderAddressesOnRoundTrip() {
        val bt = AudioInputSelection.Specific(
            SavedMicDescriptor(
                deviceType = AudioDeviceTypes.TYPE_BLUETOOTH_SCO,
                address = " aa:bb:cc:dd:ee:ff ",
                productName = "  Sony   WF-1000XM5 ",
                displayName = "Sony WF-1000XM5"
            )
        )
        val decoded = MicrophonePreferencesSerializer.parseFromMap(
            MicrophonePreferencesSerializer.toMap(bt)
        ) as AudioInputSelection.Specific

        assertEquals("AA:BB:CC:DD:EE:FF", decoded.descriptor.address)
        assertEquals("Sony WF-1000XM5", decoded.descriptor.productName)
    }
}
