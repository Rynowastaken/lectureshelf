package com.ryno.classrecorder.core.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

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
            MicrophonePreferencesSerializer.KEY_MODE to MicrophonePreferencesSerializer.MODE_SPECIFIC,
            MicrophonePreferencesSerializer.KEY_DEVICE_TYPE to 0,
            MicrophonePreferencesSerializer.KEY_DISPLAY_NAME to "Broken"
        )
        assertEquals(AudioInputSelection.Auto, MicrophonePreferencesSerializer.parseFromMap(corrupt))

        val negative = mapOf(
            MicrophonePreferencesSerializer.KEY_MODE to MicrophonePreferencesSerializer.MODE_SPECIFIC,
            MicrophonePreferencesSerializer.KEY_DEVICE_TYPE to -5
        )
        assertEquals(AudioInputSelection.Auto, MicrophonePreferencesSerializer.parseFromMap(negative))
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
