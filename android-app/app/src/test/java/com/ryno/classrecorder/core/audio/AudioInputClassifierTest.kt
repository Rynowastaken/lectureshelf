package com.ryno.classrecorder.core.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioInputClassifierTest {

    @Test
    fun filtersOutNonSourceAndUnsupportedInputTypes() {
        val raw = listOf(
            RawAudioInputDevice(1, AudioDeviceTypes.TYPE_BUILTIN_MIC, "Pixel 9", "bottom", isSource = true),
            RawAudioInputDevice(2, AudioDeviceTypes.TYPE_BUILTIN_MIC, "Speaker", "bottom", isSource = false),
            RawAudioInputDevice(3, AudioDeviceTypes.TYPE_TELEPHONY, "Telephony", "", isSource = true),
            RawAudioInputDevice(4, AudioDeviceTypes.TYPE_REMOTE_SUBMIX, "Submix", "", isSource = true),
            RawAudioInputDevice(5, AudioDeviceTypes.TYPE_FM_TUNER, "FM", "", isSource = true),
            RawAudioInputDevice(6, AudioDeviceTypes.TYPE_IP, "IP", "", isSource = true),
            RawAudioInputDevice(7, AudioDeviceTypes.TYPE_BUS, "Bus", "", isSource = true),
            RawAudioInputDevice(8, AudioDeviceTypes.TYPE_ECHO_REFERENCE, "AEC", "", isSource = true),
            RawAudioInputDevice(9, AudioDeviceTypes.TYPE_BLUETOOTH_A2DP, "Sony WH", "AA:BB:CC:DD:EE:FF", isSource = true),
            RawAudioInputDevice(10, AudioDeviceTypes.TYPE_USB_ACCESSORY, "Car Dock", "", isSource = true),
            RawAudioInputDevice(11, AudioDeviceTypes.TYPE_LINE_ANALOG, "Phantom Line", "", isSource = true),
            RawAudioInputDevice(12, AudioDeviceTypes.TYPE_USB_DEVICE, "Rode NT-USB Mini", "card=2;device=0", isSource = true)
        )

        val classified = AudioInputClassifier.classifyDevices(raw, sdkInt = 35, buildModel = "Pixel 9")
        assertEquals(2, classified.size)
        assertEquals(AudioInputCategory.USB_MIC, classified[0].category)
        assertEquals("Rode NT-USB Mini", classified[0].displayName)
        assertEquals(AudioInputCategory.BUILTIN_MIC, classified[1].category)
        assertEquals("Built-in mic", classified[1].displayName)
    }

    @Test
    fun excludesBleHeadsetOnApiBelow31() {
        val raw = listOf(
            RawAudioInputDevice(1, AudioDeviceTypes.TYPE_BLE_HEADSET, "Galaxy Buds3", "AA:BB:CC:DD:EE:01"),
            RawAudioInputDevice(2, AudioDeviceTypes.TYPE_BLUETOOTH_SCO, "Galaxy Buds3", "AA:BB:CC:DD:EE:01")
        )

        val api30 = AudioInputClassifier.classifyDevices(raw, sdkInt = 30)
        assertEquals(1, api30.size)
        assertEquals(AudioInputCategory.BLUETOOTH_SCO, api30[0].category)

        val api31 = AudioInputClassifier.classifyDevices(raw, sdkInt = 31)
        assertEquals(1, api31.size)
        assertEquals(AudioInputCategory.BLUETOOTH_LE, api31[0].category)
        assertTrue(api31[0].matchesDeviceId(1))
        assertTrue(api31[0].matchesDeviceId(2))
    }

    @Test
    fun labelsMultipleBuiltInMicsByPositionAndDeduplicatesSameAddress() {
        val raw = listOf(
            RawAudioInputDevice(10, AudioDeviceTypes.TYPE_BUILTIN_MIC, "24031PN0DC", "bottom"),
            RawAudioInputDevice(11, AudioDeviceTypes.TYPE_BUILTIN_MIC, "24031PN0DC", "bottom"),
            RawAudioInputDevice(12, AudioDeviceTypes.TYPE_BUILTIN_MIC, "24031PN0DC", "back"),
            RawAudioInputDevice(13, AudioDeviceTypes.TYPE_BUILTIN_MIC, "24031PN0DC", "top")
        )

        val classified = AudioInputClassifier.classifyDevices(raw, sdkInt = 35, buildModel = "24031PN0DC")
        assertEquals(3, classified.size)
        assertEquals("Built-in mic (Bottom)", classified[0].displayName)
        assertEquals(setOf(10, 11), classified[0].aliasIds)
        assertEquals("Built-in mic (Back)", classified[1].displayName)
        assertEquals("Built-in mic (Top)", classified[2].displayName)
    }

    @Test
    fun suppressesGenericAndModelNamesAndDisambiguatesDuplicates() {
        val raw = listOf(
            RawAudioInputDevice(1, AudioDeviceTypes.TYPE_WIRED_HEADSET, "Pixel 9 Pro", ""),
            RawAudioInputDevice(2, AudioDeviceTypes.TYPE_USB_DEVICE, "USB Audio\u0000", "card=1;device=0"),
            RawAudioInputDevice(3, AudioDeviceTypes.TYPE_USB_DEVICE, "  Shure   MV7  ", "card=2;device=0"),
            RawAudioInputDevice(4, AudioDeviceTypes.TYPE_USB_DEVICE, "Shure MV7", "card=3;device=0")
        )

        val classified = AudioInputClassifier.classifyDevices(raw, sdkInt = 35, buildModel = "Pixel 9 Pro")
        assertEquals(4, classified.size)
        assertEquals("Shure MV7 1", classified[0].displayName)
        assertEquals("Shure MV7 2", classified[1].displayName)
        assertEquals("USB microphone", classified[2].displayName)
        assertEquals("Wired headset", classified[3].displayName)
        assertEquals("3.5 mm jack", classified[3].detailLabel)
    }

    @Test
    fun sortsByExternalPriorityThenBuiltIn() {
        val raw = listOf(
            RawAudioInputDevice(1, AudioDeviceTypes.TYPE_BUILTIN_MIC, "Phone", "bottom"),
            RawAudioInputDevice(2, AudioDeviceTypes.TYPE_BLUETOOTH_SCO, "AirPods", "11:22:33:44:55:66"),
            RawAudioInputDevice(3, AudioDeviceTypes.TYPE_WIRED_HEADSET, "EarPods", ""),
            RawAudioInputDevice(4, AudioDeviceTypes.TYPE_USB_HEADSET, "Apple USB-C", "card=1;device=0"),
            RawAudioInputDevice(5, AudioDeviceTypes.TYPE_USB_DEVICE, "DJI Mic 2", "card=2;device=0"),
            RawAudioInputDevice(6, AudioDeviceTypes.TYPE_BLE_HEADSET, "Pixel Buds Pro 2", "AA:BB:CC:DD:EE:FF")
        )

        val classified = AudioInputClassifier.classifyDevices(raw, sdkInt = 35)
        assertEquals(
            listOf(
                AudioInputCategory.USB_MIC,
                AudioInputCategory.USB_HEADSET,
                AudioInputCategory.WIRED_HEADSET,
                AudioInputCategory.BLUETOOTH_LE,
                AudioInputCategory.BLUETOOTH_SCO,
                AudioInputCategory.BUILTIN_MIC
            ),
            classified.map { it.category }
        )
    }

    @Test
    fun normalizesPlaceholderAddressesToEmpty() {
        assertEquals("", AudioInputClassifier.normalizeAddress("00:00:00:00:00:00"))
        assertEquals("", AudioInputClassifier.normalizeAddress("02:00:00:00:00:00"))
        assertEquals("", AudioInputClassifier.normalizeAddress("   "))
        assertEquals("AA:BB:CC:DD:EE:FF", AudioInputClassifier.normalizeAddress(" aa:bb:cc:dd:ee:ff "))
        assertFalse(AudioInputClassifier.isSupportedInputType(AudioDeviceTypes.TYPE_TELEPHONY, 35))
    }
}
