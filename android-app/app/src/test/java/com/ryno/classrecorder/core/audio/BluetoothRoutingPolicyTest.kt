package com.ryno.classrecorder.core.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BluetoothRoutingPolicyTest {

    private fun dev(type: Int, name: String): AudioInputDevice =
        AudioInputClassifier.classifyDevices(
            listOf(RawAudioInputDevice(10, type, name, "AA:BB:CC:DD:EE:FF")),
            sdkInt = 35
        ).first()

    @Test
    fun requiresBluetoothRoutingOnlyForBluetoothInputs() {
        assertEquals(
            BtRoutingDecision.NoBluetoothRoutingNeeded,
            BluetoothRoutingPolicy.decideRouting(null, sdkInt = 35, hasBluetoothConnectPermission = true)
        )
        assertEquals(
            BtRoutingDecision.NoBluetoothRoutingNeeded,
            BluetoothRoutingPolicy.decideRouting(
                dev(AudioDeviceTypes.TYPE_BUILTIN_MIC, "Phone"),
                sdkInt = 35,
                hasBluetoothConnectPermission = false
            )
        )
        assertEquals(
            BtRoutingDecision.NoBluetoothRoutingNeeded,
            BluetoothRoutingPolicy.decideRouting(
                dev(AudioDeviceTypes.TYPE_USB_DEVICE, "Rode NT-USB"),
                sdkInt = 35,
                hasBluetoothConnectPermission = false
            )
        )
        assertEquals(
            BtRoutingDecision.NoBluetoothRoutingNeeded,
            BluetoothRoutingPolicy.decideRouting(
                dev(AudioDeviceTypes.TYPE_WIRED_HEADSET, "EarPods"),
                sdkInt = 35,
                hasBluetoothConnectPermission = false
            )
        )
    }

    @Test
    fun branchesCorrectlyBetweenApi29To30AndApi31Plus() {
        val sco = dev(AudioDeviceTypes.TYPE_BLUETOOTH_SCO, "AirPods")
        val ble = dev(AudioDeviceTypes.TYPE_BLE_HEADSET, "Galaxy Buds3")

        assertTrue(
            BluetoothRoutingPolicy.decideRouting(sco, sdkInt = 30, hasBluetoothConnectPermission = false)
                is BtRoutingDecision.UseLegacyScoApi29To30
        )
        assertTrue(
            BluetoothRoutingPolicy.decideRouting(
                sco,
                sdkInt = 30,
                hasBluetoothConnectPermission = false,
                isScoAvailableOffCall = false
            ) is BtRoutingDecision.FallbackUnsupported
        )
        assertTrue(
            BluetoothRoutingPolicy.decideRouting(ble, sdkInt = 30, hasBluetoothConnectPermission = true)
                is BtRoutingDecision.FallbackUnsupported
        )
        assertTrue(
            BluetoothRoutingPolicy.decideRouting(sco, sdkInt = 31, hasBluetoothConnectPermission = true)
                is BtRoutingDecision.UseCommunicationDeviceApi31
        )
        assertTrue(
            BluetoothRoutingPolicy.decideRouting(ble, sdkInt = 35, hasBluetoothConnectPermission = true)
                is BtRoutingDecision.UseCommunicationDeviceApi31
        )
    }

    @Test
    fun blocksRoutingOnApi31PlusWhenPermissionMissing() {
        val sco = dev(AudioDeviceTypes.TYPE_BLUETOOTH_SCO, "AirPods")
        assertTrue(
            BluetoothRoutingPolicy.decideRouting(sco, sdkInt = 31, hasBluetoothConnectPermission = false)
                is BtRoutingDecision.FallbackPermissionDenied
        )
    }

    @Test
    fun preservesExactDefaultLadderWhenNoBtTransportActive() {
        val defaultLadder = BluetoothRoutingPolicy.buildRecorderLadder(null)
        assertEquals(2, defaultLadder.size)
        assertFalse(defaultLadder[0].useVoiceCommunicationSource)
        assertFalse(defaultLadder[0].useDefaultSource)
        assertEquals(128_000, defaultLadder[0].bitRate)
        assertEquals(44_100, defaultLadder[0].sampleRate)

        assertTrue(defaultLadder[1].useDefaultSource)
        assertEquals(64_000, defaultLadder[1].bitRate)
        assertEquals(16_000, defaultLadder[1].sampleRate)

        val scoLadder = BluetoothRoutingPolicy.buildRecorderLadder(BtTransportKind.SCO)
        assertTrue(scoLadder[0].useVoiceCommunicationSource)
        assertEquals(16_000, scoLadder[0].sampleRate)

        val bleLadder = BluetoothRoutingPolicy.buildRecorderLadder(BtTransportKind.BLE_AUDIO)
        assertTrue(bleLadder[0].useVoiceCommunicationSource)
        assertEquals(32_000, bleLadder[0].sampleRate)
    }

    @Test
    fun canEnterCommunicationModeBlocksActiveCallsAndRingtone() {
        assertTrue(BluetoothRoutingPolicy.canEnterCommunicationMode(BluetoothRoutingPolicy.AUDIO_MODE_NORMAL))
        assertTrue(BluetoothRoutingPolicy.canEnterCommunicationMode(BluetoothRoutingPolicy.AUDIO_MODE_IN_COMMUNICATION))
        assertFalse(BluetoothRoutingPolicy.canEnterCommunicationMode(BluetoothRoutingPolicy.AUDIO_MODE_RINGTONE))
        assertFalse(BluetoothRoutingPolicy.canEnterCommunicationMode(BluetoothRoutingPolicy.AUDIO_MODE_IN_CALL))
    }

    @Test
    fun cleanupTrackerIsIdempotentAndRespectsActiveCellularCalls() {
        val tracker = BtRoutingCleanupTracker()

        // Releasing before acquire is a no-op
        val (hadBefore, modeBefore) = tracker.consumeForRelease(BluetoothRoutingPolicy.AUDIO_MODE_NORMAL)
        assertFalse(hadBefore)
        assertNull(modeBefore)

        // Acquire from MODE_NORMAL, release while still in MODE_IN_COMMUNICATION -> restores MODE_NORMAL
        tracker.markAcquired(targetDeviceId = 42, previousAudioMode = BluetoothRoutingPolicy.AUDIO_MODE_NORMAL)
        assertTrue(tracker.isActive)
        val (had1, mode1) = tracker.consumeForRelease(BluetoothRoutingPolicy.AUDIO_MODE_IN_COMMUNICATION)
        assertTrue(had1)
        assertEquals(BluetoothRoutingPolicy.AUDIO_MODE_NORMAL, mode1)
        assertFalse(tracker.isActive)

        // Second release is strictly idempotent
        val (had2, mode2) = tracker.consumeForRelease(BluetoothRoutingPolicy.AUDIO_MODE_IN_COMMUNICATION)
        assertFalse(had2)
        assertNull(mode2)

        // If an incoming cellular call moved system to MODE_IN_CALL, never clobber it
        tracker.markAcquired(targetDeviceId = 43, previousAudioMode = BluetoothRoutingPolicy.AUDIO_MODE_NORMAL)
        val (had3, mode3) = tracker.consumeForRelease(BluetoothRoutingPolicy.AUDIO_MODE_IN_CALL)
        assertTrue(had3)
        assertNull(mode3)
    }
}
