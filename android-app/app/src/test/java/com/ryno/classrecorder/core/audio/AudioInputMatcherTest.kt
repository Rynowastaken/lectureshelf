package com.ryno.classrecorder.core.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioInputMatcherTest {

    private fun dev(
        id: Int,
        type: Int,
        productName: String,
        address: String = ""
    ): AudioInputDevice = AudioInputClassifier.classifyDevices(
        listOf(RawAudioInputDevice(id, type, productName, address)),
        sdkInt = 35
    ).first()

    @Test
    fun matchesByExactTypeAndAddressEvenWhenIdAndNameChange() {
        val saved = SavedMicDescriptor(
            deviceType = AudioDeviceTypes.TYPE_BLUETOOTH_SCO,
            address = "AA:BB:CC:DD:EE:FF",
            productName = "Old Name",
            displayName = "Old Name"
        )
        val live = dev(99, AudioDeviceTypes.TYPE_BLUETOOTH_SCO, "Renamed Buds", "aa:bb:cc:dd:ee:ff")
        val result = AudioInputMatcher.match(AudioInputSelection.Specific(saved), listOf(live))

        assertTrue(result is MicMatchResult.Matched)
        val matched = result as MicMatchResult.Matched
        assertEquals(99, matched.device.id)
        assertEquals(MatchConfidence.EXACT_ADDRESS, matched.confidence)
    }

    @Test
    fun recoversUsbMicWhenAlsaAddressChangesByProductName() {
        val saved = SavedMicDescriptor(
            deviceType = AudioDeviceTypes.TYPE_USB_DEVICE,
            address = "card=2;device=0",
            productName = "Rode NT-USB Mini",
            displayName = "Rode NT-USB Mini"
        )
        val live = dev(42, AudioDeviceTypes.TYPE_USB_DEVICE, "Rode NT-USB Mini", "card=4;device=0")
        val result = AudioInputMatcher.match(AudioInputSelection.Specific(saved), listOf(live))

        assertTrue(result is MicMatchResult.Matched)
        val matched = result as MicMatchResult.Matched
        assertEquals(42, matched.device.id)
        assertEquals(MatchConfidence.TYPE_AND_PRODUCT_NAME, matched.confidence)
    }

    @Test
    fun rejectsDifferentBluetoothHeadsetWithSameProductName() {
        val saved = SavedMicDescriptor(
            deviceType = AudioDeviceTypes.TYPE_BLUETOOTH_SCO,
            address = "AA:BB:CC:DD:EE:01",
            productName = "AirPods Pro",
            displayName = "AirPods Pro"
        )
        val friendsAirPods = dev(5, AudioDeviceTypes.TYPE_BLUETOOTH_SCO, "AirPods Pro", "AA:BB:CC:DD:EE:02")
        val result = AudioInputMatcher.match(AudioInputSelection.Specific(saved), listOf(friendsAirPods))

        assertTrue(result is MicMatchResult.FallbackToDefault)
        assertEquals(
            MicFallbackReason.UNAVAILABLE_BEFORE_START,
            (result as MicMatchResult.FallbackToDefault).reason
        )
    }

    @Test
    fun rejectsUnrelatedSingleBluetoothOrUsbDeviceInTier3() {
        val savedBt = SavedMicDescriptor(
            deviceType = AudioDeviceTypes.TYPE_BLUETOOTH_SCO,
            address = "AA:BB:CC:DD:EE:01",
            productName = "AirPods Pro",
            displayName = "AirPods Pro"
        )
        val carAudio = dev(7, AudioDeviceTypes.TYPE_BLUETOOTH_SCO, "Toyota HandsFree", "11:22:33:44:55:66")
        assertTrue(
            AudioInputMatcher.match(AudioInputSelection.Specific(savedBt), listOf(carAudio))
                is MicMatchResult.FallbackToDefault
        )

        val savedUsb = SavedMicDescriptor(
            deviceType = AudioDeviceTypes.TYPE_USB_DEVICE,
            address = "card=1;device=0",
            productName = "Rode NT-USB",
            displayName = "Rode NT-USB"
        )
        val otherUsb = dev(8, AudioDeviceTypes.TYPE_USB_DEVICE, "Generic Webcam", "card=2;device=0")
        assertTrue(
            AudioInputMatcher.match(AudioInputSelection.Specific(savedUsb), listOf(otherUsb))
                is MicMatchResult.FallbackToDefault
        )
    }

    @Test
    fun matchesUniqueAnalogWiredHeadsetWhenMetadataIsBlank() {
        val saved = SavedMicDescriptor(
            deviceType = AudioDeviceTypes.TYPE_WIRED_HEADSET,
            address = "",
            productName = "",
            displayName = "Wired headset"
        )
        val plugged = dev(15, AudioDeviceTypes.TYPE_WIRED_HEADSET, "", "")
        val result = AudioInputMatcher.match(AudioInputSelection.Specific(saved), listOf(plugged))

        assertTrue(result is MicMatchResult.Matched)
        assertEquals(MatchConfidence.UNIQUE_ANALOG_TYPE, (result as MicMatchResult.Matched).confidence)
    }

    @Test
    fun resolvesBluetoothPermissionDeniedToFallbackWhilePreservingSelection() {
        val bt = dev(20, AudioDeviceTypes.TYPE_BLE_HEADSET, "Pixel Buds Pro 2", "AA:BB:CC:DD:EE:FF")
        val builtIn = dev(1, AudioDeviceTypes.TYPE_BUILTIN_MIC, "Phone", "bottom")
        val selection = AudioInputSelection.Specific(bt.descriptor)

        val state = AudioInputMatcher.resolveIdleState(
            selection = selection,
            connected = listOf(bt, builtIn),
            hasBluetoothConnectPermission = false
        )

        assertTrue(state is ActiveMicState.FallbackToDefault)
        val fb = state as ActiveMicState.FallbackToDefault
        assertEquals(MicFallbackReason.BLUETOOTH_PERMISSION_DENIED, fb.reason)
        assertEquals("Built-in mic", fb.activeLabel)
    }

    @Test
    fun handlesMidRecordingDisconnectAndLatchesOnReconnect() {
        val usb = dev(30, AudioDeviceTypes.TYPE_USB_DEVICE, "DJI Mic 2", "card=2;device=0")
        val builtIn = dev(1, AudioDeviceTypes.TYPE_BUILTIN_MIC, "Phone", "bottom")
        val selection = AudioInputSelection.Specific(usb.descriptor)

        val initial: ActiveMicState = ActiveMicState.PreferredActive(usb)

        // Unplug USB mid-recording
        val afterDisconnect = AudioInputMatcher.onDevicesChangedDuringRecording(
            current = initial,
            selection = selection,
            connected = listOf(builtIn),
            isPaused = false
        )
        assertTrue(afterDisconnect is ActiveMicState.FallbackToDefault)
        val fb = afterDisconnect as ActiveMicState.FallbackToDefault
        assertEquals(MicFallbackReason.DISCONNECTED_MID_RECORDING, fb.reason)
        assertTrue(fb.latchedForCurrentTake)
        assertFalse(fb.preferredReconnectedWhileLatched)

        // Plug USB back in during same take -> stays latched, flags ready next
        val reconnectedUsb = dev(99, AudioDeviceTypes.TYPE_USB_DEVICE, "DJI Mic 2", "card=3;device=0")
        val afterReconnect = AudioInputMatcher.onDevicesChangedDuringRecording(
            current = afterDisconnect,
            selection = selection,
            connected = listOf(reconnectedUsb, builtIn),
            isPaused = false
        )
        assertTrue(afterReconnect is ActiveMicState.FallbackToDefault)
        val fb2 = afterReconnect as ActiveMicState.FallbackToDefault
        assertTrue(fb2.latchedForCurrentTake)
        assertTrue(fb2.preferredReconnectedWhileLatched)

        // Next idle check automatically restores DJI Mic 2
        val idleAfterStop = AudioInputMatcher.resolveIdleState(
            selection = selection,
            connected = listOf(reconnectedUsb, builtIn),
            hasBluetoothConnectPermission = true
        )
        assertTrue(idleAfterStop is ActiveMicState.PreferredActive)
        assertEquals(99, (idleAfterStop as ActiveMicState.PreferredActive).device.id)
    }

    @Test
    fun handlesDisconnectWhilePausedDistinctly() {
        val usb = dev(30, AudioDeviceTypes.TYPE_USB_DEVICE, "Shure MV88+", "card=1;device=0")
        val builtIn = dev(1, AudioDeviceTypes.TYPE_BUILTIN_MIC, "Phone", "bottom")
        val selection = AudioInputSelection.Specific(usb.descriptor)

        val afterDisconnect = AudioInputMatcher.onDevicesChangedDuringRecording(
            current = ActiveMicState.PreferredActive(usb),
            selection = selection,
            connected = listOf(builtIn),
            isPaused = true
        )
        assertTrue(afterDisconnect is ActiveMicState.FallbackToDefault)
        assertEquals(
            MicFallbackReason.DISCONNECTED_WHILE_PAUSED,
            (afterDisconnect as ActiveMicState.FallbackToDefault).reason
        )
    }
}
