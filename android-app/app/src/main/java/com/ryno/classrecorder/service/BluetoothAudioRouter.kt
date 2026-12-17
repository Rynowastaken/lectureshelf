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
import com.ryno.classrecorder.core.audio.AudioInputClassifier
import com.ryno.classrecorder.core.audio.AudioInputDevice
import com.ryno.classrecorder.core.audio.BluetoothRoutingPolicy
import com.ryno.classrecorder.core.audio.BtRoutingCleanupTracker
import com.ryno.classrecorder.core.audio.BtRoutingDecision
import com.ryno.classrecorder.core.audio.BtTransportKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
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

    private var released = false
    private var generation = 0L
    private var disconnectCallbackArmed = false
    private var pendingReady: CompletableDeferred<Boolean>? = null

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
        val ready = CompletableDeferred<Boolean>()
        return try {
            val currentMode = runCatching { am.mode }.getOrDefault(AudioManager.MODE_NORMAL)
            if (!BluetoothRoutingPolicy.canEnterCommunicationMode(currentMode)) {
                return BtRouteAcquisitionResult(active = false, fallbackReason = "Audio mode busy")
            }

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

            var attemptGeneration = 0L
            val listener = AudioManager.OnCommunicationDeviceChangedListener { device ->
                var shouldNotifyDisconnect = false
                synchronized(lock) {
                    if (released || generation != attemptGeneration) return@synchronized
                    if (!ready.isCompleted) {
                        if (device != null && device.id == commTarget.id) {
                            ready.complete(true)
                        }
                    } else if (
                        disconnectCallbackArmed &&
                        cleanupTracker.isActive &&
                        (device == null || device.id != commTarget.id)
                    ) {
                        disconnectCallbackArmed = false
                        shouldNotifyDisconnect = true
                    }
                }
                if (shouldNotifyDisconnect) {
                    Log.w(TAG, "BT communication device dropped mid-recording (new=${device?.id}/${device?.type})")
                    release()
                    onUnexpectedDisconnect()
                }
            }

            val coroutineContext = currentCoroutineContext()
            var accepted = false
            var abortedReason: String? = null
            synchronized(lock) {
                if (released || !coroutineContext.isActive) {
                    abortedReason = "Cancelled or released"
                    return@synchronized
                }
                val modeNow = runCatching { am.mode }.getOrDefault(AudioManager.MODE_NORMAL)
                if (!BluetoothRoutingPolicy.canEnterCommunicationMode(modeNow)) {
                    abortedReason = "Audio mode busy"
                    return@synchronized
                }
                commListener?.let { prior ->
                    runCatching { am.removeOnCommunicationDeviceChangedListener(prior) }
                    commListener = null
                }
                disconnectCallbackArmed = false
                attemptGeneration = ++generation
                pendingReady = ready
                enterCommunicationModeLocked(am, commTarget.id, modeNow)
                commListener = listener
                am.addOnCommunicationDeviceChangedListener(appContext.mainExecutor, listener)
                accepted = am.setCommunicationDevice(commTarget)
            }

            if (abortedReason != null) {
                if (!coroutineContext.isActive) {
                    throw CancellationException("Bluetooth route acquisition cancelled")
                }
                return BtRouteAcquisitionResult(active = false, fallbackReason = abortedReason)
            }

            if (!accepted) {
                release()
                return BtRouteAcquisitionResult(
                    active = false,
                    fallbackReason = "setCommunicationDevice returned false"
                )
            }

            val currentComm = am.communicationDevice
            if (currentComm != null && currentComm.id == commTarget.id) {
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

            val armed = synchronized(lock) {
                if (released || generation != attemptGeneration || !cleanupTracker.isActive) {
                    false
                } else {
                    disconnectCallbackArmed = true
                    true
                }
            }
            if (!armed) {
                release()
                return BtRouteAcquisitionResult(
                    active = false,
                    fallbackReason = "Router released during handshake"
                )
            }

            val inputDevice = findMatchingInputDevice(am, commTarget, targetDevice)
            BtRouteAcquisitionResult(
                active = true,
                transport = transport,
                preferredInputDevice = inputDevice
            )
        } catch (e: CancellationException) {
            release()
            throw e
        } catch (e: SecurityException) {
            Log.w(TAG, "Bluetooth permission denied during API 31+ routing", e)
            release()
            BtRouteAcquisitionResult(active = false, fallbackReason = "SecurityException")
        } catch (e: Exception) {
            Log.w(TAG, "API 31+ Bluetooth routing failed: ${e.message}")
            release()
            BtRouteAcquisitionResult(active = false, fallbackReason = e.message)
        } finally {
            synchronized(lock) {
                if (pendingReady === ready) {
                    pendingReady = null
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun acquireLegacySco(
        am: AudioManager,
        targetDevice: AudioInputDevice
    ): BtRouteAcquisitionResult {
        val ready = CompletableDeferred<Boolean>()
        return try {
            val currentMode = runCatching { am.mode }.getOrDefault(AudioManager.MODE_NORMAL)
            if (!BluetoothRoutingPolicy.canEnterCommunicationMode(currentMode)) {
                return BtRouteAcquisitionResult(active = false, fallbackReason = "Audio mode busy")
            }

            val inputDevice = AndroidAudioInputMonitor.resolvePlatformInputDevice(appContext, targetDevice)
                ?: return BtRouteAcquisitionResult(
                    active = false,
                    fallbackReason = "No SCO input device found"
                )

            var attemptGeneration = 0L
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context?, intent: Intent?) {
                    if (intent?.action != AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED) return
                    val state = intent.getIntExtra(
                        AudioManager.EXTRA_SCO_AUDIO_STATE,
                        AudioManager.SCO_AUDIO_STATE_ERROR
                    )
                    when (state) {
                        AudioManager.SCO_AUDIO_STATE_CONNECTED -> {
                            synchronized(lock) {
                                if (released || generation != attemptGeneration) return
                                scoConnectedOnce = true
                                if (!ready.isCompleted) ready.complete(true)
                            }
                        }
                        AudioManager.SCO_AUDIO_STATE_ERROR -> {
                            synchronized(lock) {
                                if (released || generation != attemptGeneration) return
                                if (!ready.isCompleted) ready.complete(false)
                            }
                        }
                        AudioManager.SCO_AUDIO_STATE_DISCONNECTED -> {
                            if (isInitialStickyBroadcast) return
                            var shouldNotifyDisconnect = false
                            synchronized(lock) {
                                if (released || generation != attemptGeneration) return
                                if (disconnectCallbackArmed && cleanupTracker.isActive && scoConnectedOnce) {
                                    disconnectCallbackArmed = false
                                    shouldNotifyDisconnect = true
                                }
                            }
                            if (shouldNotifyDisconnect) {
                                Log.w(TAG, "Legacy SCO disconnected mid-recording")
                                release()
                                onUnexpectedDisconnect()
                            }
                        }
                    }
                }
            }

            val coroutineContext = currentCoroutineContext()
            var abortedReason: String? = null
            synchronized(lock) {
                if (released || !coroutineContext.isActive) {
                    abortedReason = "Cancelled or released"
                    return@synchronized
                }
                val modeNow = runCatching { am.mode }.getOrDefault(AudioManager.MODE_NORMAL)
                if (!BluetoothRoutingPolicy.canEnterCommunicationMode(modeNow)) {
                    abortedReason = "Audio mode busy"
                    return@synchronized
                }
                scoReceiver?.let { prior ->
                    runCatching { appContext.unregisterReceiver(prior) }
                    scoReceiver = null
                }
                scoConnectedOnce = false
                disconnectCallbackArmed = false
                attemptGeneration = ++generation
                pendingReady = ready
                enterCommunicationModeLocked(am, inputDevice.id, modeNow)
                scoReceiver = receiver
                appContext.registerReceiver(receiver, IntentFilter(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED))
                am.startBluetoothSco()
                am.isBluetoothScoOn = true
            }

            if (abortedReason != null) {
                if (!coroutineContext.isActive) {
                    throw CancellationException("Bluetooth SCO acquisition cancelled")
                }
                return BtRouteAcquisitionResult(active = false, fallbackReason = abortedReason)
            }

            val connected = withTimeoutOrNull(BT_HANDSHAKE_TIMEOUT_MS) { ready.await() } == true
            if (!connected) {
                release()
                return BtRouteAcquisitionResult(
                    active = false,
                    fallbackReason = "Timed out waiting for legacy SCO"
                )
            }

            val armed = synchronized(lock) {
                if (released || generation != attemptGeneration || !cleanupTracker.isActive) {
                    false
                } else {
                    disconnectCallbackArmed = true
                    true
                }
            }
            if (!armed) {
                release()
                return BtRouteAcquisitionResult(
                    active = false,
                    fallbackReason = "Router released during SCO handshake"
                )
            }

            BtRouteAcquisitionResult(
                active = true,
                transport = BtTransportKind.SCO,
                preferredInputDevice = inputDevice
            )
        } catch (e: CancellationException) {
            release()
            throw e
        } catch (e: SecurityException) {
            Log.w(TAG, "Bluetooth permission denied during legacy SCO routing", e)
            release()
            BtRouteAcquisitionResult(active = false, fallbackReason = "SecurityException")
        } catch (e: Exception) {
            Log.w(TAG, "Legacy SCO routing failed: ${e.message}")
            release()
            BtRouteAcquisitionResult(active = false, fallbackReason = e.message)
        } finally {
            synchronized(lock) {
                if (pendingReady === ready) {
                    pendingReady = null
                }
            }
        }
    }

    private fun matchCommunicationDevice(
        candidates: List<AudioDeviceInfo>,
        target: AudioInputDevice
    ): AudioDeviceInfo? {
        val targetAddr = AudioInputClassifier.normalizeAddress(target.descriptor.address)
        val targetProd = AudioInputClassifier.normalizeProductName(target.descriptor.productName)
        return candidates.firstOrNull { it.id == target.id || it.id in target.aliasIds }
            ?: candidates.firstOrNull {
                it.type == target.deviceType &&
                    targetAddr.isNotEmpty() &&
                    AudioInputClassifier.normalizeAddress(runCatching { it.address }.getOrNull()) == targetAddr
            }
            ?: candidates.firstOrNull {
                targetAddr.isNotEmpty() &&
                    AudioInputClassifier.normalizeAddress(runCatching { it.address }.getOrNull()) == targetAddr
            }
            ?: candidates.firstOrNull {
                it.type == target.deviceType &&
                    targetProd.isNotEmpty() &&
                    AudioInputClassifier.normalizeProductName(runCatching { it.productName?.toString() }.getOrNull())
                        .equals(targetProd, ignoreCase = true)
            }
    }

    private fun findMatchingInputDevice(
        am: AudioManager,
        commDevice: AudioDeviceInfo,
        target: AudioInputDevice
    ): AudioDeviceInfo? {
        val inputs = runCatching { am.getDevices(AudioManager.GET_DEVICES_INPUTS) }
            .getOrDefault(emptyArray())
            .filter { it.isSource }
        val commAddr = AudioInputClassifier.normalizeAddress(runCatching { commDevice.address }.getOrNull())
        val commProd = AudioInputClassifier.normalizeProductName(runCatching { commDevice.productName?.toString() }.getOrNull())
        return inputs.firstOrNull { it.id == target.id || it.id in target.aliasIds }
            ?: inputs.firstOrNull { it.id == commDevice.id }
            ?: inputs.firstOrNull {
                it.type == commDevice.type &&
                    commAddr.isNotEmpty() &&
                    AudioInputClassifier.normalizeAddress(runCatching { it.address }.getOrNull()) == commAddr
            }
            ?: inputs.firstOrNull {
                commAddr.isNotEmpty() &&
                    AudioInputClassifier.normalizeAddress(runCatching { it.address }.getOrNull()) == commAddr
            }
            ?: inputs.firstOrNull {
                it.type == commDevice.type &&
                    commProd.isNotEmpty() &&
                    AudioInputClassifier.normalizeProductName(runCatching { it.productName?.toString() }.getOrNull())
                        .equals(commProd, ignoreCase = true)
            }
    }

    private fun enterCommunicationModeLocked(am: AudioManager, targetDeviceId: Int, currentMode: Int) {
        cleanupTracker.markAcquired(targetDeviceId, previousAudioMode = currentMode)
        runCatching { am.mode = AudioManager.MODE_IN_COMMUNICATION }
    }

    /**
     * Idempotent cleanup safe to call from stopInternal, discardInternal, mid-recording
     * disconnect, start failure, onDestroy, or crash failsafe.
     */
    fun release() = synchronized(lock) {
        released = true
        disconnectCallbackArmed = false
        pendingReady?.let { deferred ->
            if (!deferred.isCompleted) deferred.complete(false)
            pendingReady = null
        }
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
