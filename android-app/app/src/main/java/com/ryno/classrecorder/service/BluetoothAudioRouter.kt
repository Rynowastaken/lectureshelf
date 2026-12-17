package com.ryno.classrecorder.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import com.ryno.classrecorder.core.audio.AudioInputDevice
import com.ryno.classrecorder.core.audio.BluetoothRoutingPolicy
import com.ryno.classrecorder.core.audio.BtRoutingCleanupTracker
import com.ryno.classrecorder.core.audio.BtRoutingDecision
import com.ryno.classrecorder.core.audio.BtTransportKind
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

data class BtRouteAcquisitionResult(
    val active: Boolean,
    val transport: BtTransportKind? = null,
    val preferredInputDevice: AudioDeviceInfo? = null,
    val fallbackReason: String? = null
)

/**
 * API-guarded Bluetooth SCO (API 29-30) and Bluetooth BLE Audio / SCO communication-device
 * (API 31+) router owned by [RecordingService].
 *
 * Guarantees idempotent cleanup and safe AudioManager.mode restoration across all exit paths.
 */
class BluetoothAudioRouter(
    private val context: Context,
    private val onUnexpectedDisconnect: () -> Unit
) {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(AudioManager::class.java)
    private val lock = Any()
    private val cleanupTracker = BtRoutingCleanupTracker()

    // API 31+
    private var commListener: AudioManager.OnCommunicationDeviceChangedListener? = null

    // API 29-30
    private var scoReceiver: BroadcastReceiver? = null
    private var scoConnectedOnce = false

    suspend fun acquireRoute(targetDevice: AudioInputDevice): BtRouteAcquisitionResult {
        val am = audioManager
            ?: return BtRouteAcquisitionResult(active = false, fallbackReason = "AudioManager unavailable")

        val hasBtPerm = AndroidAudioInputMonitor.hasBluetoothConnectPermission(appContext)
        @Suppress("DEPRECATION")
        val scoAvailableOffCall = runCatching { am.isBluetoothScoAvailableOffCall }.getOrDefault(false)

        return when (
            val decision = BluetoothRoutingPolicy.decideRouting(
                targetDevice = targetDevice,
                sdkInt = Build.VERSION.SDK_INT,
                hasBluetoothConnectPermission = hasBtPerm,
                isScoAvailableOffCall = scoAvailableOffCall
            )
        ) {
            BtRoutingDecision.NoBluetoothRoutingNeeded ->
                BtRouteAcquisitionResult(active = false)

            is BtRoutingDecision.FallbackPermissionDenied ->
                BtRouteAcquisitionResult(active = false, fallbackReason = "BLUETOOTH_CONNECT not granted")

            is BtRoutingDecision.FallbackUnsupported ->
                BtRouteAcquisitionResult(active = false, fallbackReason = decision.reason)

            is BtRoutingDecision.UseCommunicationDeviceApi31 -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    acquireApi31Plus(am, decision.targetDevice)
                } else {
                    BtRouteAcquisitionResult(active = false, fallbackReason = "API < 31")
                }
            }

            is BtRoutingDecision.UseLegacyScoApi29To30 ->
                acquireLegacySco(am, decision.targetDevice)
        }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private suspend fun acquireApi31Plus(
        am: AudioManager,
        targetDevice: AudioInputDevice
    ): BtRouteAcquisitionResult {
        return try {
            val commCandidates = am.availableCommunicationDevices.filter {
                it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
            }
            val commTarget = matchCommunicationDevice(commCandidates, targetDevice)
                ?: return BtRouteAcquisitionResult(
                    active = false,
                    fallbackReason = "No matching BT communication device available"
                )

            val transport = if (commTarget.type == AudioDeviceInfo.TYPE_BLE_HEADSET) {
                BtTransportKind.BLE_AUDIO
            } else {
                BtTransportKind.SCO
            }

            val ready = CompletableDeferred<Boolean>()
            val listener = AudioManager.OnCommunicationDeviceChangedListener { device ->
                if (!ready.isCompleted) {
                    if (device != null && (device.id == commTarget.id || device.type == commTarget.type)) {
                        ready.complete(true)
                    }
                } else if (cleanupTracker.isActive && (device == null || device.type != commTarget.type)) {
                    Log.w(TAG, "BT communication device dropped mid-recording (new=${device?.type})")
                    release()
                    onUnexpectedDisconnect()
                }
            }

            synchronized(lock) {
                enterCommunicationModeLocked(am, commTarget.id)
                commListener = listener
                am.addOnCommunicationDeviceChangedListener(appContext.mainExecutor, listener)
            }

            val accepted = am.setCommunicationDevice(commTarget)
            if (!accepted) {
                release()
                return BtRouteAcquisitionResult(
                    active = false,
                    fallbackReason = "setCommunicationDevice returned false"
                )
            }

            val currentComm = am.communicationDevice
            if (currentComm != null && (currentComm.id == commTarget.id || currentComm.type == commTarget.type)) {
                ready.complete(true)
            }

            val connected = withTimeoutOrNull(BT_HANDSHAKE_TIMEOUT_MS) { ready.await() } == true
            if (!connected) {
                release()
                return BtRouteAcquisitionResult(
                    active = false,
                    fallbackReason = "Timed out waiting for BT communication route"
                )
            }

            val inputDevice = findMatchingInputDevice(am, commTarget, targetDevice)
            BtRouteAcquisitionResult(
                active = true,
                transport = transport,
                preferredInputDevice = inputDevice
            )
        } catch (e: SecurityException) {
            Log.w(TAG, "Bluetooth permission denied during API 31+ routing", e)
            release()
            BtRouteAcquisitionResult(active = false, fallbackReason = "SecurityException")
        } catch (e: Exception) {
            Log.w(TAG, "API 31+ Bluetooth routing failed: ${e.message}")
            release()
            BtRouteAcquisitionResult(active = false, fallbackReason = e.message)
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun acquireLegacySco(
        am: AudioManager,
        targetDevice: AudioInputDevice
    ): BtRouteAcquisitionResult {
        return try {
            val inputDevice = AndroidAudioInputMonitor.resolvePlatformInputDevice(appContext, targetDevice)
                ?: am.getDevices(AudioManager.GET_DEVICES_INPUTS)
                    .firstOrNull { it.isSource && it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
                ?: return BtRouteAcquisitionResult(
                    active = false,
                    fallbackReason = "No SCO input device found"
                )

            val ready = CompletableDeferred<Boolean>()
            scoConnectedOnce = false

            val receiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context?, intent: Intent?) {
                    if (intent?.action != AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED) return
                    val state = intent.getIntExtra(
                        AudioManager.EXTRA_SCO_AUDIO_STATE,
                        AudioManager.SCO_AUDIO_STATE_ERROR
                    )
                    when (state) {
                        AudioManager.SCO_AUDIO_STATE_CONNECTED -> {
                            scoConnectedOnce = true
                            if (!ready.isCompleted) ready.complete(true)
                        }
                        AudioManager.SCO_AUDIO_STATE_ERROR -> {
                            if (!ready.isCompleted) ready.complete(false)
                        }
                        AudioManager.SCO_AUDIO_STATE_DISCONNECTED -> {
                            if (isInitialStickyBroadcast) return
                            if (!ready.isCompleted && scoConnectedOnce) {
                                ready.complete(false)
                            } else if (cleanupTracker.isActive && scoConnectedOnce) {
                                Log.w(TAG, "Legacy SCO disconnected mid-recording")
                                release()
                                onUnexpectedDisconnect()
                            }
                        }
                    }
                }
            }

            synchronized(lock) {
                enterCommunicationModeLocked(am, inputDevice.id)
                scoReceiver = receiver
                appContext.registerReceiver(receiver, IntentFilter(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED))
            }

            am.startBluetoothSco()
            am.isBluetoothScoOn = true

            val connected = withTimeoutOrNull(BT_HANDSHAKE_TIMEOUT_MS) { ready.await() } == true
            if (!connected) {
                release()
                return BtRouteAcquisitionResult(
                    active = false,
                    fallbackReason = "Timed out waiting for legacy SCO"
                )
            }

            BtRouteAcquisitionResult(
                active = true,
                transport = BtTransportKind.SCO,
                preferredInputDevice = inputDevice
            )
        } catch (e: SecurityException) {
            Log.w(TAG, "Bluetooth permission denied during legacy SCO routing", e)
            release()
            BtRouteAcquisitionResult(active = false, fallbackReason = "SecurityException")
        } catch (e: Exception) {
            Log.w(TAG, "Legacy SCO routing failed: ${e.message}")
            release()
            BtRouteAcquisitionResult(active = false, fallbackReason = e.message)
        }
    }

    private fun matchCommunicationDevice(
        candidates: List<AudioDeviceInfo>,
        target: AudioInputDevice
    ): AudioDeviceInfo? {
        val targetAddr = target.descriptor.address
        val targetProd = target.descriptor.productName
        return candidates.firstOrNull { it.id == target.id || it.id in target.aliasIds }
            ?: candidates.firstOrNull {
                it.type == target.deviceType &&
                    targetAddr.isNotEmpty() &&
                    runCatching { it.address }.getOrDefault("").equals(targetAddr, ignoreCase = true)
            }
            ?: candidates.firstOrNull {
                targetAddr.isNotEmpty() &&
                    runCatching { it.address }.getOrDefault("").equals(targetAddr, ignoreCase = true)
            }
            ?: candidates.firstOrNull {
                it.type == target.deviceType &&
                    targetProd.isNotEmpty() &&
                    runCatching { it.productName?.toString().orEmpty() }.getOrDefault("")
                        .equals(targetProd, ignoreCase = true)
            }
            ?: candidates.firstOrNull { it.type == target.deviceType }
    }

    private fun findMatchingInputDevice(
        am: AudioManager,
        commDevice: AudioDeviceInfo,
        target: AudioInputDevice
    ): AudioDeviceInfo? {
        val inputs = runCatching { am.getDevices(AudioManager.GET_DEVICES_INPUTS) }
            .getOrDefault(emptyArray())
            .filter { it.isSource }
        val commAddr = runCatching { commDevice.address.orEmpty() }.getOrDefault("")
        return inputs.firstOrNull { it.id == target.id || it.id in target.aliasIds }
            ?: inputs.firstOrNull { it.id == commDevice.id }
            ?: inputs.firstOrNull {
                it.type == commDevice.type &&
                    commAddr.isNotBlank() &&
                    runCatching { it.address.orEmpty() }.getOrDefault("").equals(commAddr, ignoreCase = true)
            }
            ?: inputs.firstOrNull { it.type == commDevice.type }
    }

    private fun enterCommunicationModeLocked(am: AudioManager, targetDeviceId: Int) {
        val currentMode = runCatching { am.mode }.getOrDefault(AudioManager.MODE_NORMAL)
        if (BluetoothRoutingPolicy.canEnterCommunicationMode(currentMode)) {
            cleanupTracker.markAcquired(targetDeviceId, previousAudioMode = currentMode)
            runCatching { am.mode = AudioManager.MODE_IN_COMMUNICATION }
        } else {
            cleanupTracker.markAcquired(targetDeviceId, previousAudioMode = null)
        }
    }

    /**
     * Idempotent cleanup safe to call from stopInternal, discardInternal, mid-recording
     * disconnect, start failure, onDestroy, or crash failsafe.
     */
    fun release() = synchronized(lock) {
        val am = audioManager ?: return@synchronized
        val currentMode = runCatching { am.mode }.getOrDefault(AudioManager.MODE_NORMAL)
        val (hadActive, modeToRestore) = cleanupTracker.consumeForRelease(currentMode)
        scoConnectedOnce = false

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            commListener?.let { l ->
                runCatching { am.removeOnCommunicationDeviceChangedListener(l) }
                commListener = null
            }
            if (hadActive) {
                runCatching { am.clearCommunicationDevice() }
            }
        } else {
            scoReceiver?.let { r ->
                runCatching { appContext.unregisterReceiver(r) }
                scoReceiver = null
            }
            if (hadActive) {
                @Suppress("DEPRECATION")
                runCatching {
                    am.isBluetoothScoOn = false
                    am.stopBluetoothSco()
                }
            }
        }

        if (modeToRestore != null) {
            runCatching { am.mode = modeToRestore }
        }
    }

    companion object {
        private const val TAG = "BluetoothAudioRouter"
        // Bounded to 1.5s so MCP's 2.0s startRecordingFromAgent poll never times out
        // even if a Bluetooth headset fails to connect and falls back to Default.
        private const val BT_HANDSHAKE_TIMEOUT_MS = 1_500L
    }
}
