package com.ryno.classrecorder.core.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
    fun crossMatchesDualModeBluetoothBleAndScoByNormalizedAddress() {
        val savedBle = SavedMicDescriptor(
            deviceType = AudioDeviceTypes.TYPE_BLE_HEADSET,
            address = "AA:BB:CC:DD:EE:FF",
            productName = "Pixel Buds Pro 2",
            displayName = "Pixel Buds Pro 2"
        )
        val liveSco = dev(51, AudioDeviceTypes.TYPE_BLUETOOTH_SCO, "Pixel Buds Pro 2", "aa:bb:cc:dd:ee:ff")

        val bleToSco = AudioInputMatcher.match(AudioInputSelection.Specific(savedBle), listOf(liveSco))
        assertTrue(bleToSco is MicMatchResult.Matched)
        assertEquals(51, (bleToSco as MicMatchResult.Matched).device.id)
        assertEquals(MatchConfidence.EXACT_ADDRESS, bleToSco.confidence)

        val savedSco = savedBle.copy(deviceType = AudioDeviceTypes.TYPE_BLUETOOTH_SCO)
        val liveBle = dev(52, AudioDeviceTypes.TYPE_BLE_HEADSET, "Pixel Buds Pro 2", "aa:bb:cc:dd:ee:ff")

        val scoToBle = AudioInputMatcher.match(AudioInputSelection.Specific(savedSco), listOf(liveBle))
        assertTrue(scoToBle is MicMatchResult.Matched)
        assertEquals(52, (scoToBle as MicMatchResult.Matched).device.id)
        assertEquals(MatchConfidence.EXACT_ADDRESS, scoToBle.confidence)

        // When both exact type and cross type are present, prefer exact deviceType first.
        val exactPreferred = AudioInputMatcher.match(
            AudioInputSelection.Specific(savedBle),
            listOf(liveSco, liveBle)
        )
        assertTrue(exactPreferred is MicMatchResult.Matched)
        assertEquals(52, (exactPreferred as MicMatchResult.Matched).device.id)
    }

    @Test
    fun crossMatchesDualModeBluetoothByProductNameWithAddressConflictGuard() {
        val savedBleNoAddr = SavedMicDescriptor(
            deviceType = AudioDeviceTypes.TYPE_BLE_HEADSET,
            address = "",
            productName = "Galaxy Buds3 Pro",
            displayName = "Galaxy Buds3 Pro"
        )
        val liveScoNoAddr = dev(61, AudioDeviceTypes.TYPE_BLUETOOTH_SCO, "Galaxy Buds3 Pro", "")
        val matched = AudioInputMatcher.match(
            AudioInputSelection.Specific(savedBleNoAddr),
            listOf(liveScoNoAddr)
        )
        assertTrue(matched is MicMatchResult.Matched)
        assertEquals(61, (matched as MicMatchResult.Matched).device.id)
        assertEquals(MatchConfidence.TYPE_AND_PRODUCT_NAME, matched.confidence)

        // Different non-empty MAC addresses must NOT cross-match even if productName matches.
        val savedBleWithAddr = savedBleNoAddr.copy(address = "AA:BB:CC:DD:EE:01")
        val otherScoWithAddr = dev(62, AudioDeviceTypes.TYPE_BLUETOOTH_SCO, "Galaxy Buds3 Pro", "AA:BB:CC:DD:EE:02")
        val rejected = AudioInputMatcher.match(
            AudioInputSelection.Specific(savedBleWithAddr),
            listOf(otherScoWithAddr)
        )
        assertTrue(rejected is MicMatchResult.FallbackToDefault)
        assertEquals(
            MicFallbackReason.UNAVAILABLE_BEFORE_START,
            (rejected as MicMatchResult.FallbackToDefault).reason
        )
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
    fun onDevicesChangedDuringRecordingRespectsMissingBluetoothPermission() {
        val bt = dev(20, AudioDeviceTypes.TYPE_BLE_HEADSET, "Pixel Buds Pro 2", "AA:BB:CC:DD:EE:FF")
        val builtIn = dev(1, AudioDeviceTypes.TYPE_BUILTIN_MIC, "Phone", "bottom")
        val selection = AudioInputSelection.Specific(bt.descriptor)

        val latched = ActiveMicState.FallbackToDefault(
            savedName = bt.displayName,
            fallbackDevice = builtIn,
            reason = MicFallbackReason.DISCONNECTED_MID_RECORDING,
            latchedForCurrentTake = true,
            preferredReconnectedWhileLatched = false
        )

        // Even when BLE headset reappears, missing BLUETOOTH_CONNECT excludes BT from fallbackDevice
        // and prevents setting preferredReconnectedWhileLatched = true.
        val next = AudioInputMatcher.onDevicesChangedDuringRecording(
            current = latched,
            selection = selection,
            connected = listOf(bt, builtIn),
            isPaused = false,
            hasBluetoothConnectPermission = false
        )

        assertTrue(next is ActiveMicState.FallbackToDefault)
        val fb = next as ActiveMicState.FallbackToDefault
        assertEquals(builtIn, fb.fallbackDevice)
        assertFalse(fb.preferredReconnectedWhileLatched)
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

    @Test
    fun savedUnavailableDescriptorHidesRowForPermissionDeniedAndAmbiguousMatch() {
        val bt = dev(20, AudioDeviceTypes.TYPE_BLE_HEADSET, "Pixel Buds Pro 2", "AA:BB:CC:DD:EE:FF")
        val builtIn = dev(1, AudioDeviceTypes.TYPE_BUILTIN_MIC, "Phone", "bottom")
        val selection = AudioInputSelection.Specific(bt.descriptor)

        val permDeniedSnapshot = MicUiSnapshot(
            selection = selection,
            availableDevices = listOf(bt, builtIn),
            activeState = ActiveMicState.FallbackToDefault(
                savedName = bt.displayName,
                fallbackDevice = builtIn,
                reason = MicFallbackReason.BLUETOOTH_PERMISSION_DENIED
            ),
            hasBluetoothConnectPermission = false
        )
        assertNull(permDeniedSnapshot.savedUnavailableDescriptor)

        val ambiguousSnapshot = MicUiSnapshot(
            selection = selection,
            availableDevices = listOf(bt, builtIn),
            activeState = ActiveMicState.FallbackToDefault(
                savedName = bt.displayName,
                fallbackDevice = builtIn,
                reason = MicFallbackReason.AMBIGUOUS_MATCH
            )
        )
        assertNull(ambiguousSnapshot.savedUnavailableDescriptor)

        val unavailableSnapshot = MicUiSnapshot(
            selection = selection,
            availableDevices = listOf(builtIn),
            activeState = ActiveMicState.FallbackToDefault(
                savedName = bt.displayName,
                fallbackDevice = builtIn,
                reason = MicFallbackReason.UNAVAILABLE_BEFORE_START
            )
        )
        assertNotNull(unavailableSnapshot.savedUnavailableDescriptor)
        assertEquals(bt.descriptor, unavailableSnapshot.savedUnavailableDescriptor)
    }
}
