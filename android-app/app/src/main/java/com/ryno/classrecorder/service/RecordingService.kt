package com.ryno.classrecorder.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.media.AudioRouting
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import com.ryno.classrecorder.MainActivity
import com.ryno.classrecorder.R
import com.ryno.classrecorder.core.AppRecordingBridge
import com.ryno.classrecorder.core.CourseSlot
import com.ryno.classrecorder.core.CaptureOwnership
import com.ryno.classrecorder.core.RecordingCheckpoint
import com.ryno.classrecorder.core.JsonModels
import com.ryno.classrecorder.core.MicrophonePreferences
import com.ryno.classrecorder.core.RecordingFailsafe
import com.ryno.classrecorder.core.RecordingLiveUpdatePolicy
import com.ryno.classrecorder.core.RecordingRecord
import com.ryno.classrecorder.core.RustCore
import com.ryno.classrecorder.core.audio.ActiveMicState
import com.ryno.classrecorder.core.audio.AudioInputClassifier
import com.ryno.classrecorder.core.audio.AudioInputDevice
import com.ryno.classrecorder.core.audio.AudioInputMatcher
import com.ryno.classrecorder.core.audio.AudioInputSelection
import com.ryno.classrecorder.core.audio.BluetoothRoutingPolicy
import com.ryno.classrecorder.core.audio.BtTransportKind
import com.ryno.classrecorder.core.audio.MicFallbackReason
import com.ryno.classrecorder.ui.screens.UiFormatters
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

data class RecorderState(
    val isRecording: Boolean = false,
    val isPaused: Boolean = false,
    val elapsedMs: Long = 0L,
    val amplitude: Float = 0f,
    val activeRecording: RecordingRecord? = null,
    val activeMicLabel: String? = null,
    val isMicFallback: Boolean = false,
    val micFallbackNotice: String? = null,
    val isExternalActiveMic: Boolean = false
)

class RecordingService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val lifecycleLock = ReentrantLock()

    private var recorder: MediaRecorder? = null
    private var activeOutputPath: String? = null
    private var tickerJob: Job? = null
    private var checkpointJob: Job? = null
    private var startJob: Job? = null
    private var disconnectWatchdogJob: Job? = null
    private var startGeneration: Long = 0L
    private var lastCommandId: Int = 0
    private var btDisconnectedDuringStart: Boolean = false
    private var pendingPreparedRecordingId: String? = null
    private var startElapsedRealtimeMs: Long = 0L
    private var accumulatedMs: Long = 0L
    // A dismissal on stock Android demotes only this recording; it never stops capture.
    private var dismissedLiveUpdateId: String? = null

    private var sessionSelection: AudioInputSelection = AudioInputSelection.Auto
    private var sessionActiveMic: ActiveMicState = ActiveMicState.SystemDefault(null)
    private var btRouter: BluetoothAudioRouter? = null
    private var unregisterDeviceCallback: (() -> Unit)? = null
    private var routingListener: AudioRouting.OnRoutingChangedListener? = null
    private var recordingCallback: AudioManager.AudioRecordingCallback? = null
    private var lastSilencedNotified: Boolean = false

    override fun onCreate() {
        super.onCreate()
        installCrashFailsafe()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastCommandId = startId
        // A notification (or queued command) from take A must not stop take B.
        val expected = intent?.getStringExtra(EXTRA_RECORDING_ID)
        if (expected != null && expected != _state.value.activeRecording?.id) {
            if (!_state.value.isRecording && startJob?.isActive != true) stopSelfResult(startId)
            return START_NOT_STICKY
        }
        when (intent?.action) {
            ACTION_START -> {
                val courseJson = intent.getStringExtra(EXTRA_COURSE_JSON) ?: "{}"
                startInternal(courseJson)
            }
            ACTION_STOP -> stopInternal()
            ACTION_DISCARD -> discardInternal()
            ACTION_TOGGLE_PAUSE -> togglePauseInternal()
            ACTION_DISMISS_LIVE_UPDATE -> lifecycleLock.withLock {
                val id = _state.value.activeRecording?.id
                if (id != null && id == expected && _state.value.isRecording) {
                    dismissedLiveUpdateId = id
                }
            }
        }
        if (!_state.value.isRecording && startJob?.isActive != true) stopSelfResult(startId)
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val active = lifecycleLock.withLock {
            _state.value.isRecording || startJob?.isActive == true
        }
        if (active) {
            stopInternal()
        }
        super.onTaskRemoved(rootIntent)
    }

    private fun installCrashFailsafe() {
        if (crashHandlerInstalled) return
        crashHandlerInstalled = true
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                activeInstance?.handleUncaughtCrashBestEffort()
            } catch (t: Throwable) {
                Log.e(TAG, "Crash failsafe failed while saving recording", t)
            } finally {
                previous?.uncaughtException(thread, throwable)
            }
        }
    }

    private fun handleUncaughtCrashBestEffort() {
        val locked = runCatching {
            lifecycleLock.tryLock(500L, TimeUnit.MILLISECONDS)
        }.getOrDefault(false)
        if (!locked) return
        try {
            val current = _state.value
            if (!current.isRecording) return
            val rec = current.activeRecording
            val outputPath = activeOutputPath ?: rec?.filePath
            val elapsed = currentElapsedMsLocked(current.isPaused)
            val mr = recorder
            recorder = null
            runCatching { mr?.stop() }
            runCatching { mr?.release() }
            if (rec != null && !outputPath.isNullOrBlank()) {
                RecordingFailsafe.saveCheckpoint(filesDir, rec.id, outputPath, elapsed)
            }
        } finally {
            if (locked) {
                lifecycleLock.unlock()
            }
        }
    }

    private fun currentElapsedMsLocked(isPaused: Boolean): Long {
        return if (isPaused) {
            accumulatedMs.coerceAtLeast(0L)
        } else {
            val delta = (SystemClock.elapsedRealtime() - startElapsedRealtimeMs).coerceAtLeast(0L)
            (accumulatedMs + delta).coerceAtLeast(0L)
        }
    }

    private fun startForegroundSafely(notification: Notification): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    notificationIdFor(this),
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                )
            } else {
                startForeground(notificationIdFor(this), notification)
            }
            true
        } catch (e: SecurityException) {
            Log.e(TAG, "startForeground failed due to missing microphone permission", e)
            false
        } catch (e: IllegalStateException) {
            // Includes ForegroundServiceStartNotAllowedException on API 31+
            Log.e(TAG, "startForeground not allowed in current state", e)
            false
        }
    }

    private fun startInternal(courseJson: String) {
        lifecycleLock.withLock {
            if (_state.value.isRecording || startJob?.isActive == true) return

            dismissedLiveUpdateId = null
            createNotificationChannel()
            val hasMicPermission = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            val initialCourseName = runCatching {
                val obj = JSONObject(courseJson)
                obj.optString("courseName", "").ifBlank { obj.optString("name", "") }
            }.getOrDefault("").ifBlank { "Lecture recording" }

            // Satisfy the FGS contract immediately before any disk/JNI/SQLite work.
            val fgStarted = startForegroundSafely(buildNotification(initialCourseName, isPaused = false))
            if (!hasMicPermission) {
                _recorderEvents.tryEmit("Allow microphone access to record.")
                if (fgStarted) stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return
            }
            if (!fgStarted) {
                _recorderEvents.tryEmit("Can't start recording in the background. Open LectureShelf to start.")
                stopSelf()
                return
            }

            AppRecordingBridge.ensureCoreInitialized(this)

            val rec = CaptureOwnership.prepare {
                runCatching {
                    val obj = JSONObject(RustCore.prepareRecording(courseJson))
                    if (obj.optBoolean("ok")) JsonModels.parseRecording(obj.getJSONObject("data")) else null
                }.getOrNull()
            }
            if (rec == null) {
                _recorderEvents.tryEmit("Failed to prepare recording")
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return
            }

            if (rec.courseName.isNotBlank() && rec.courseName != initialCourseName) {
                refreshLiveNotificationLocked(rec.courseName, isPaused = false, elapsedMs = 0L)
            }

            val selection = MicrophonePreferences.load(this)
            val connected = AndroidAudioInputMonitor.queryInputDevices(this)
            val hasBtPerm = AndroidAudioInputMonitor.hasBluetoothConnectPermission(this)
            val resolvedIdle = AudioInputMatcher.resolveIdleState(selection, connected, hasBtPerm)

            sessionSelection = selection
            val attemptGeneration = ++startGeneration
            btDisconnectedDuringStart = false
            pendingPreparedRecordingId = rec.id
            activeInstance = this

            if (resolvedIdle is ActiveMicState.PreferredActive && resolvedIdle.device.category.isBluetooth) {
                // Asynchronous Bluetooth SCO/BLE negotiation off the main thread so the 5s FGS
                // deadline is already satisfied and the UI thread never blocks.
                val targetDevice = resolvedIdle.device
                val router = BluetoothAudioRouter(this) {
                    handleUnexpectedBluetoothDisconnect()
                }
                btRouter = router
                startJob = scope.launch {
                    val btResult = withContext(Dispatchers.IO) {
                        router.acquireRoute(targetDevice)
                    }
                    lifecycleLock.withLock {
                        if (attemptGeneration != startGeneration) {
                            router.release()
                            if (pendingPreparedRecordingId == rec.id) {
                                cleanupAbortedStartLocked(rec.id)
                            } else {
                                runCatching { RustCore.deleteRecording(rec.id) }
                                CaptureOwnership.release(rec.id)
                            }
                            return@withLock
                        }
                        val finalActiveState: ActiveMicState
                        val preferredInfo: AudioDeviceInfo?
                        val activeTransport: BtTransportKind?
                        if (btResult.active && btResult.preferredInputDevice != null && !btDisconnectedDuringStart) {
                            finalActiveState = resolvedIdle
                            preferredInfo = btResult.preferredInputDevice
                            activeTransport = btResult.transport
                        } else {
                            router.release()
                            if (btRouter === router) {
                                btRouter = null
                            }
                            val latestConnected = AndroidAudioInputMonitor.queryInputDevices(this@RecordingService)
                            finalActiveState = ActiveMicState.FallbackToDefault(
                                savedName = targetDevice.displayName,
                                fallbackDevice = AudioInputMatcher.predictSystemDefault(
                                    connected = latestConnected,
                                    excludeBluetooth = true
                                ),
                                reason = when {
                                    btDisconnectedDuringStart -> MicFallbackReason.DISCONNECTED_MID_RECORDING
                                    btResult.fallbackReason == "BLUETOOTH_CONNECT not granted" ->
                                        MicFallbackReason.BLUETOOTH_PERMISSION_DENIED
                                    else -> MicFallbackReason.ROUTING_FAILED
                                },
                                latchedForCurrentTake = true
                            )
                            preferredInfo = null
                            activeTransport = null
                        }
                        finishStartLocked(
                            rec = rec,
                            initialActiveState = finalActiveState,
                            preferredDevice = preferredInfo,
                            btTransport = activeTransport
                        )
                    }
                }
            } else {
                val preferredInfo: AudioDeviceInfo?
                val initialActiveState: ActiveMicState
                when (resolvedIdle) {
                    is ActiveMicState.SystemDefault -> {
                        preferredInfo = null
                        initialActiveState = resolvedIdle
                    }
                    is ActiveMicState.PreferredActive -> {
                        val liveDevice = AndroidAudioInputMonitor.resolvePlatformInputDevice(this, resolvedIdle.device)
                        if (liveDevice != null) {
                            preferredInfo = liveDevice
                            initialActiveState = resolvedIdle
                        } else {
                            preferredInfo = null
                            initialActiveState = ActiveMicState.FallbackToDefault(
                                savedName = resolvedIdle.device.displayName,
                                fallbackDevice = AudioInputMatcher.predictSystemDefault(
                                    connected = connected,
                                    excludeBluetooth = !hasBtPerm
                                ),
                                reason = MicFallbackReason.UNAVAILABLE_BEFORE_START,
                                latchedForCurrentTake = true
                            )
                        }
                    }
                    is ActiveMicState.FallbackToDefault -> {
                        preferredInfo = null
                        initialActiveState = resolvedIdle.copy(latchedForCurrentTake = true)
                    }
                }
                finishStartLocked(
                    rec = rec,
                    initialActiveState = initialActiveState,
                    preferredDevice = preferredInfo,
                    btTransport = null
                )
            }
        }
    }

    private fun finishStartLocked(
        rec: RecordingRecord,
        initialActiveState: ActiveMicState,
        preferredDevice: AudioDeviceInfo?,
        btTransport: BtTransportKind?
    ) {
        val fallbackPath = RecordingFailsafe.fallbackFile(filesDir, rec.id).absolutePath

        var effectiveState = initialActiveState
        var effectivePreferred = preferredDevice
        var effectiveBtTransport = btTransport

        if (btDisconnectedDuringStart &&
            (effectiveBtTransport != null ||
                (effectiveState is ActiveMicState.PreferredActive && effectiveState.device.category.isBluetooth))
        ) {
            btRouter?.release()
            btRouter = null
            effectivePreferred = null
            effectiveBtTransport = null
            val latestConnected = AndroidAudioInputMonitor.queryInputDevices(this)
            val savedName = when (val st = effectiveState) {
                is ActiveMicState.PreferredActive -> st.device.displayName
                is ActiveMicState.FallbackToDefault -> st.savedName
                is ActiveMicState.SystemDefault -> "Bluetooth mic"
            }
            effectiveState = ActiveMicState.FallbackToDefault(
                savedName = savedName,
                fallbackDevice = AudioInputMatcher.predictSystemDefault(
                    connected = latestConnected,
                    excludeBluetooth = true
                ),
                reason = MicFallbackReason.DISCONNECTED_MID_RECORDING,
                latchedForCurrentTake = true
            )
        }
        btDisconnectedDuringStart = false

        var started = startRecorderWithFallback(
            outputPath = rec.filePath,
            preferredDevice = effectivePreferred,
            btTransport = effectiveBtTransport
        ) ?: startRecorderWithFallback(
            outputPath = fallbackPath,
            preferredDevice = effectivePreferred,
            btTransport = effectiveBtTransport
        )

        // If a specific preferred device or BT transport failed to prepare/start,
        // release BT routing and retry once cleanly on Default so lecture capture never fails.
        if (started == null && (effectivePreferred != null || effectiveBtTransport != null)) {
            btRouter?.release()
            btRouter = null
            val latestConnected = AndroidAudioInputMonitor.queryInputDevices(this)
            val hasBtPerm = AndroidAudioInputMonitor.hasBluetoothConnectPermission(this)
            val excludeBt = effectiveBtTransport != null ||
                (effectiveState is ActiveMicState.PreferredActive && effectiveState.device.category.isBluetooth) ||
                !hasBtPerm
            val savedName = when (val st = effectiveState) {
                is ActiveMicState.PreferredActive -> st.device.displayName
                is ActiveMicState.FallbackToDefault -> st.savedName
                is ActiveMicState.SystemDefault -> "Selected mic"
            }
            effectiveState = ActiveMicState.FallbackToDefault(
                savedName = savedName,
                fallbackDevice = AudioInputMatcher.predictSystemDefault(
                    connected = latestConnected,
                    excludeBluetooth = excludeBt
                ),
                reason = MicFallbackReason.ROUTING_FAILED,
                latchedForCurrentTake = true
            )
            started = startRecorderWithFallback(
                outputPath = rec.filePath,
                preferredDevice = null,
                btTransport = null
            ) ?: startRecorderWithFallback(
                outputPath = fallbackPath,
                preferredDevice = null,
                btTransport = null
            )
        }

        if (started == null) {
            releaseAudioRoutingLocked()
            recorder?.release()
            recorder = null
            activeOutputPath = null
            pendingPreparedRecordingId = null
            activeInstance = null
            runCatching { RustCore.deleteRecording(rec.id) }
            CaptureOwnership.release(rec.id)
            _recorderEvents.tryEmit("Couldn't start recording. Check microphone access and available storage.")
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }

        recorder = started.recorder
        activeOutputPath = started.outputPath
        pendingPreparedRecordingId = null
        sessionActiveMic = if (started.preferredRejected && effectiveState is ActiveMicState.PreferredActive) {
            val latestConnected = AndroidAudioInputMonitor.queryInputDevices(this)
            val hasBtPerm = AndroidAudioInputMonitor.hasBluetoothConnectPermission(this)
            ActiveMicState.FallbackToDefault(
                savedName = effectiveState.device.displayName,
                fallbackDevice = AudioInputMatcher.predictSystemDefault(
                    connected = latestConnected,
                    excludeBluetooth = effectiveState.device.category.isBluetooth || !hasBtPerm
                ),
                reason = MicFallbackReason.ROUTING_FAILED,
                latchedForCurrentTake = true
            )
        } else {
            effectiveState
        }

        // Probe routedDevice once immediately after start() in case the HAL doesn't fire
        // OnRoutingChangedListener for the initial route.
        val initialRoutedDevice = resolveRoutedDevice(runCatching { started.recorder.routedDevice }.getOrNull())
        val activeLabel = initialRoutedDevice?.displayName ?: sessionActiveMic.activeLabel
        val isExternalActive = initialRoutedDevice?.category?.isExternal ?: isExternalMicState(sessionActiveMic)
        val isFallback = sessionActiveMic is ActiveMicState.FallbackToDefault
        val fallbackNotice = formatFallbackNotice(sessionActiveMic)

        accumulatedMs = 0L
        startElapsedRealtimeMs = SystemClock.elapsedRealtime()
        RecordingFailsafe.saveCheckpoint(filesDir, rec.id, activeOutputPath ?: rec.filePath, 0L)
        _state.value = RecorderState(
            isRecording = true,
            isPaused = false,
            elapsedMs = 0L,
            amplitude = 0f,
            activeRecording = rec,
            activeMicLabel = activeLabel,
            isMicFallback = isFallback,
            micFallbackNotice = fallbackNotice,
            isExternalActiveMic = isExternalActive
        )

        refreshLiveNotificationLocked(rec.courseName, isPaused = false, elapsedMs = 0L)

        registerSessionDeviceMonitorLocked()
        registerAudioRecordingCallbackLocked()
        startTicker()
        startCheckpointLoop()
    }

    private fun cleanupAbortedStartLocked(recordingId: String) {
        releaseAudioRoutingLocked()
        pendingPreparedRecordingId = null
        btDisconnectedDuringStart = false
        activeInstance = null
        runCatching { RustCore.deleteRecording(recordingId) }
        CaptureOwnership.release(recordingId)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private data class StartedRecorder(
        val recorder: MediaRecorder,
        val outputPath: String,
        val preferredRejected: Boolean
    )

    private fun startRecorderWithFallback(
        outputPath: String,
        preferredDevice: AudioDeviceInfo?,
        btTransport: BtTransportKind?
    ): StartedRecorder? {
        val ladder = BluetoothRoutingPolicy.buildRecorderLadder(btTransport)
        for (spec in ladder) {
            var mr: MediaRecorder? = null
            var listener: AudioRouting.OnRoutingChangedListener? = null
            try {
                File(outputPath).parentFile?.mkdirs()
                mr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    MediaRecorder(this)
                } else {
                    @Suppress("DEPRECATION")
                    MediaRecorder()
                }
                val audioSource = when {
                    spec.useVoiceCommunicationSource -> MediaRecorder.AudioSource.VOICE_COMMUNICATION
                    spec.useDefaultSource -> MediaRecorder.AudioSource.DEFAULT
                    else -> MediaRecorder.AudioSource.MIC
                }
                mr.setAudioSource(audioSource)
                mr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                mr.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                mr.setAudioEncodingBitRate(spec.bitRate)
                mr.setAudioSamplingRate(spec.sampleRate)
                mr.setOutputFile(outputPath)

                var preferredRejected = false
                if (preferredDevice != null) {
                    val accepted = runCatching { mr.setPreferredDevice(preferredDevice) }.getOrDefault(false)
                    if (!accepted) {
                        Log.w(TAG, "setPreferredDevice(${preferredDevice.id}) returned false; falling back to auto")
                        runCatching { mr.setPreferredDevice(null) }
                        preferredRejected = true
                    }
                }

                listener = AudioRouting.OnRoutingChangedListener { router ->
                    onMediaRecorderRoutingChanged(router?.routedDevice)
                }
                runCatching { mr.addOnRoutingChangedListener(listener, mainHandler) }

                mr.setOnErrorListener { source, what, extra ->
                    Log.e(TAG, "MediaRecorder error what=$what extra=$extra; saving partial recording")
                    stopInternal(expectedRecorder = source)
                }
                mr.setOnInfoListener { source, what, _ ->
                    if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED ||
                        what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED
                    ) {
                        Log.w(TAG, "MediaRecorder limit reached ($what); finalizing recording")
                        stopInternal(expectedRecorder = source)
                    }
                }
                mr.prepare()
                mr.start()
                routingListener = listener
                return StartedRecorder(
                    recorder = mr,
                    outputPath = outputPath,
                    preferredRejected = preferredRejected
                )
            } catch (e: Exception) {
                Log.w(TAG, "MediaRecorder start failed for $outputPath ($spec): ${e.message}")
                if (listener != null) {
                    runCatching { mr?.removeOnRoutingChangedListener(listener) }
                }
                runCatching { mr?.release() }
            }
        }
        return null
    }

    private fun onMediaRecorderRoutingChanged(routed: AudioDeviceInfo?) {
        lifecycleLock.withLock {
            val current = _state.value
            if (!current.isRecording) return
            val resolved = resolveRoutedDevice(routed) ?: return
            val label = resolved.displayName
            val isExternal = resolved.category.isExternal
            if (current.activeMicLabel != label || current.isExternalActiveMic != isExternal) {
                _state.value = current.copy(
                    activeMicLabel = label,
                    isExternalActiveMic = isExternal
                )
            }
        }
    }

    private fun resolveRoutedDevice(routed: AudioDeviceInfo?): AudioInputDevice? {
        if (routed == null) return null
        val connected = AndroidAudioInputMonitor.queryInputDevices(this)
        connected.firstOrNull { it.matchesDeviceId(routed.id) }?.let { return it }
        val raw = AndroidAudioInputMonitor.toRawInputDevice(routed)
        val classified = AudioInputClassifier.classifyDevices(
            rawDevices = listOf(raw),
            sdkInt = Build.VERSION.SDK_INT,
            buildModel = Build.MODEL.orEmpty(),
            buildDevice = Build.DEVICE.orEmpty(),
            buildProduct = Build.PRODUCT.orEmpty()
        )
        return classified.firstOrNull()
    }

    private fun isExternalMicState(state: ActiveMicState): Boolean = when (state) {
        is ActiveMicState.PreferredActive -> state.device.category.isExternal
        is ActiveMicState.SystemDefault -> state.predictedDevice?.category?.isExternal == true
        is ActiveMicState.FallbackToDefault -> state.fallbackDevice?.category?.isExternal == true
    }

    private fun registerSessionDeviceMonitorLocked() {
        unregisterDeviceCallback?.invoke()
        unregisterDeviceCallback = AndroidAudioInputMonitor.registerDeviceCallback(this) {
            handleDeviceTopologyChangedDuringRecording()
        }
    }

    private fun registerAudioRecordingCallbackLocked() {
        unregisterAudioRecordingCallbackLocked()
        val audioManager = getSystemService(AudioManager::class.java) ?: return
        lastSilencedNotified = false
        val callback = object : AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(configs: List<AudioRecordingConfiguration>?) {
                val isSilenced = configs?.any { it.isClientSilenced } == true
                lifecycleLock.withLock {
                    val cur = _state.value
                    if (!cur.isRecording || cur.isPaused) {
                        lastSilencedNotified = false
                        return@withLock
                    }
                    if (isSilenced && !lastSilencedNotified) {
                        lastSilencedNotified = true
                        Log.w(TAG, "Active recording silenced by another app or call")
                        _recorderEvents.tryEmit("Microphone muted by another app or call")
                    } else if (!isSilenced) {
                        lastSilencedNotified = false
                    }
                }
            }
        }
        val registered = runCatching {
            audioManager.registerAudioRecordingCallback(callback, mainHandler)
            true
        }.onFailure { e ->
            Log.w(TAG, "Failed to register AudioRecordingCallback: ${e.message}")
        }.getOrDefault(false)
        if (registered) {
            recordingCallback = callback
        }
    }

    private fun unregisterAudioRecordingCallbackLocked() {
        val callback = recordingCallback ?: return
        recordingCallback = null
        lastSilencedNotified = false
        val audioManager = getSystemService(AudioManager::class.java) ?: return
        runCatching { audioManager.unregisterAudioRecordingCallback(callback) }
    }

    private fun handleDeviceTopologyChangedDuringRecording() {
        lifecycleLock.withLock {
            val current = _state.value
            if (!current.isRecording) return
            val connected = AndroidAudioInputMonitor.queryInputDevices(this)
            val previous = sessionActiveMic
            val next = AudioInputMatcher.onDevicesChangedDuringRecording(
                current = previous,
                selection = sessionSelection,
                connected = connected,
                isPaused = current.isPaused,
                hasBluetoothConnectPermission = AndroidAudioInputMonitor.hasBluetoothConnectPermission(this)
            )
            if (next == previous) return
            sessionActiveMic = next

            if (previous is ActiveMicState.PreferredActive && next is ActiveMicState.FallbackToDefault) {
                applyMidTakeDisconnectFallbackLocked(next, current.isPaused)
            } else if (next is ActiveMicState.FallbackToDefault) {
                val notice = formatFallbackNotice(next)
                val routed = resolveRoutedDevice(runCatching { recorder?.routedDevice }.getOrNull())
                _state.value = current.copy(
                    activeMicLabel = routed?.displayName ?: current.activeMicLabel ?: next.activeLabel,
                    isMicFallback = true,
                    micFallbackNotice = notice,
                    isExternalActiveMic = routed?.category?.isExternal ?: isExternalMicState(next)
                )
            }
        }
    }

    private fun handleUnexpectedBluetoothDisconnect() {
        lifecycleLock.withLock {
            val current = _state.value
            if (!current.isRecording) {
                if (startJob?.isActive == true) {
                    btDisconnectedDuringStart = true
                }
                return
            }
            val prev = sessionActiveMic
            if (prev !is ActiveMicState.PreferredActive || !prev.device.category.isBluetooth) return
            val connected = AndroidAudioInputMonitor.queryInputDevices(this)
            val next = ActiveMicState.FallbackToDefault(
                savedName = prev.device.displayName,
                fallbackDevice = AudioInputMatcher.predictSystemDefault(connected, excludeBluetooth = true),
                reason = if (current.isPaused) {
                    MicFallbackReason.DISCONNECTED_WHILE_PAUSED
                } else {
                    MicFallbackReason.DISCONNECTED_MID_RECORDING
                },
                latchedForCurrentTake = true
            )
            sessionActiveMic = next
            applyMidTakeDisconnectFallbackLocked(next, current.isPaused)
        }
    }

    private fun applyMidTakeDisconnectFallbackLocked(
        fallback: ActiveMicState.FallbackToDefault,
        isPaused: Boolean
    ) {
        runCatching { recorder?.setPreferredDevice(null) }
        btRouter?.release()
        btRouter = null

        val current = _state.value
        val notice = formatFallbackNotice(fallback)
        val routed = resolveRoutedDevice(runCatching { recorder?.routedDevice }.getOrNull())
        val fallbackLabel = routed?.displayName ?: fallback.activeLabel
        val isExternal = routed?.category?.isExternal ?: isExternalMicState(fallback)

        _state.value = current.copy(
            activeMicLabel = fallbackLabel,
            isMicFallback = true,
            micFallbackNotice = notice,
            isExternalActiveMic = isExternal
        )

        val courseName = current.activeRecording?.courseName ?: "Lecture recording"
        val elapsed = currentElapsedMsLocked(isPaused)
        refreshLiveNotificationLocked(courseName, isPaused, elapsed)

        val eventMsg = if (isPaused) {
            "${fallback.savedName} disconnected · Will resume on default mic"
        } else {
            "${fallback.savedName} disconnected · Switched to default mic"
        }
        _recorderEvents.tryEmit(eventMsg)

        if (!isPaused) {
            armDisconnectStallWatchdogLocked(fallback.savedName)
        }
    }

    /**
     * Guards against OEM HALs that silently freeze MediaRecorder without firing OnErrorListener
     * after an external microphone detaches mid-recording. Runs on Dispatchers.IO so it works
     * even when the screen is off (unlike startTicker).
     */
    private fun armDisconnectStallWatchdogLocked(disconnectedName: String) {
        disconnectWatchdogJob?.cancel()
        val path = activeOutputPath ?: return
        val watchedRecorder = recorder ?: return
        disconnectWatchdogJob = scope.launch(Dispatchers.IO) {
            val sizeBefore = runCatching { File(path).length() }.getOrDefault(0L)
            delay(DISCONNECT_STALL_TIMEOUT_MS)
            val stalled = lifecycleLock.withLock {
                val cur = _state.value
                if (!cur.isRecording || cur.isPaused || activeOutputPath != path) {
                    false
                } else {
                    val sizeAfter = runCatching { File(path).length() }.getOrDefault(0L)
                    sizeAfter <= sizeBefore
                }
            }
            if (stalled) {
                Log.w(TAG, "Recorder stalled after $disconnectedName disconnected; finalizing safely")
                _recorderEvents.tryEmit("$disconnectedName disconnected · Saving recording")
                stopInternal(expectedRecorder = watchedRecorder)
            }
        }
    }

    private fun togglePauseInternal() {
        lifecycleLock.withLock {
            val current = _state.value
            if (!current.isRecording) return
            try {
                if (current.isPaused) {
                    recorder?.resume()
                    startElapsedRealtimeMs = SystemClock.elapsedRealtime()
                    val routed = resolveRoutedDevice(runCatching { recorder?.routedDevice }.getOrNull())
                    _state.value = current.copy(
                        isPaused = false,
                        activeMicLabel = routed?.displayName ?: current.activeMicLabel,
                        isExternalActiveMic = routed?.category?.isExternal ?: current.isExternalActiveMic
                    )
                    val active = sessionActiveMic
                    if (active is ActiveMicState.FallbackToDefault &&
                        active.reason == MicFallbackReason.DISCONNECTED_WHILE_PAUSED
                    ) {
                        armDisconnectStallWatchdogLocked(active.savedName)
                    }
                } else {
                    disconnectWatchdogJob?.cancel()
                    recorder?.pause()
                    accumulatedMs = currentElapsedMsLocked(isPaused = false)
                    _state.value = current.copy(
                        isPaused = true,
                        elapsedMs = accumulatedMs,
                        amplitude = 0f
                    )
                }
                val elapsed = currentElapsedMsLocked(_state.value.isPaused)
                current.activeRecording?.let { rec ->
                    RecordingFailsafe.saveCheckpoint(filesDir, rec.id, activeOutputPath ?: rec.filePath, elapsed)
                }
                val courseName = current.activeRecording?.courseName ?: "Lecture recording"
                refreshLiveNotificationLocked(courseName, _state.value.isPaused, elapsed)
            } catch (e: Exception) {
                Log.e(TAG, "Pause/resume failed (isPaused=${current.isPaused}): ${e.message}", e)
                if (current.isPaused) {
                    // MediaRecorder.resume() can fail if the external mic detached while paused.
                    // Finalize cleanly so the captured audio before pause is preserved.
                    _recorderEvents.tryEmit("Couldn't resume recording · Saving what was recorded so far")
                    stopInternal()
                }
            }
        }
    }

    private fun stopInternal(expectedRecorder: MediaRecorder? = null) {
        var finishingCommand = 0
        val stopSnapshot: Triple<RecordingRecord?, String?, Long>? = lifecycleLock.withLock {
            if (expectedRecorder != null && expectedRecorder !== recorder) return
            finishingCommand = lastCommandId
            val wasStarting = startJob?.isActive == true
            if (wasStarting) {
                startGeneration++
                startJob?.cancel()
                startJob = null
                pendingPreparedRecordingId?.let { cleanupAbortedStartLocked(it) }
                return@withLock null
            }

            val current = _state.value
            if (!current.isRecording) return@withLock null

            tickerJob?.cancel()
            checkpointJob?.cancel()
            disconnectWatchdogJob?.cancel()
            val totalMs = currentElapsedMsLocked(current.isPaused)

            try {
                releaseRecorder()
            } finally {
                releaseAudioRoutingLocked()
            }

            val recordedPath = activeOutputPath
            activeOutputPath = null
            activeInstance = null

            _state.value = RecorderState()
            stopForeground(STOP_FOREGROUND_REMOVE)

            Triple(current.activeRecording, recordedPath, totalMs)
        }

        if (stopSnapshot == null) return
        val (rec, recordedPath, totalMs) = stopSnapshot
        if (rec == null) {
            _finishedEvents.tryEmit(Unit)
            stopSelf()
            return
        }

        val appContext = applicationContext
        val appFilesDir = filesDir
        finalizationScope.launch {
            try {
                val captured = File(recordedPath ?: rec.filePath)
                val checkpoint = RecordingCheckpoint(rec.id, captured.absolutePath, totalMs)
                val finalFile = RecordingFailsafe.resolveOrRecoverAudioFile(appFilesDir, rec, checkpoint)
                if (finalFile == null) {
                    if (captured.isFile && captured.length() == 0L) {
                        RecordingFailsafe.clearCheckpoint(appFilesDir, rec.id)
                        runCatching { RustCore.deleteRecording(rec.id) }
                        _recorderEvents.tryEmit("No audio was recorded")
                    } else {
                        // Keep the owned fallback AND the unfinished DB row. A later
                        // startup retries when storage is available; never publish a broken path.
                        _recorderEvents.tryEmit("Storage unavailable. Reopen the app when storage is available.")
                    }
                } else {
                    val probedMs = RecordingFailsafe.probeAudioDurationMs(finalFile.absolutePath) ?: 0L
                    val finalDurationMs = maxOf(totalMs, probedMs)
                    RecordingFailsafe.completeWithRetry(appContext, rec.id, finalDurationMs)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Could not finalize recording; retaining recovery state", e)
                _recorderEvents.tryEmit("Couldn't finish saving. LectureShelf will try again next time you open it.")
            } finally {
                CaptureOwnership.release(rec.id)
                _finishedEvents.tryEmit(Unit)
                mainHandler.post {
                    lifecycleLock.withLock {
                        if (!_state.value.isRecording && startJob?.isActive != true) {
                            stopSelfResult(finishingCommand)
                        }
                    }
                }
            }
        }
    }

    private fun discardInternal() {
        lifecycleLock.withLock {
            val wasStarting = startJob?.isActive == true
            if (wasStarting) {
                startGeneration++
                startJob?.cancel()
                startJob = null
                pendingPreparedRecordingId?.let { cleanupAbortedStartLocked(it) }
                return
            }

            val current = _state.value
            if (!current.isRecording) return

            tickerJob?.cancel()
            checkpointJob?.cancel()
            disconnectWatchdogJob?.cancel()
            try {
                releaseRecorder()
            } finally {
                releaseAudioRoutingLocked()
            }

            val recordedPath = activeOutputPath
            activeOutputPath = null
            activeInstance = null

            current.activeRecording?.let { rec ->
                RecordingFailsafe.clearCheckpoint(filesDir, rec.id)
                if (recordedPath != null && recordedPath != rec.filePath) {
                    runCatching { File(recordedPath).delete() }
                }
                AppRecordingBridge.ensureCoreInitialized(this)
                try {
                    RustCore.deleteRecording(rec.id)
                } finally { CaptureOwnership.release(rec.id) }
            }

            _state.value = RecorderState()
            _finishedEvents.tryEmit(Unit)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun releaseRecorder() {
        val mr = recorder
        val listener = routingListener
        routingListener = null
        if (mr != null && listener != null) {
            runCatching { mr.removeOnRoutingChangedListener(listener) }
        }
        try {
            mr?.stop()
        } catch (e: Exception) {
            Log.w(TAG, "MediaRecorder.stop() threw; preserving file on disk: ${e.message}")
        } finally {
            runCatching { mr?.release() }
            recorder = null
        }
    }

    private fun releaseAudioRoutingLocked() {
        unregisterAudioRecordingCallbackLocked()
        unregisterDeviceCallback?.invoke()
        unregisterDeviceCallback = null
        btRouter?.release()
        btRouter = null
        sessionActiveMic = ActiveMicState.SystemDefault(null)
        sessionSelection = AudioInputSelection.Auto
    }

    private fun formatFallbackNotice(state: ActiveMicState): String? {
        val fb = state as? ActiveMicState.FallbackToDefault ?: return null
        return when {
            fb.preferredReconnectedWhileLatched -> "Using default mic now · ${fb.savedName} ready next"
            fb.reason == MicFallbackReason.BLUETOOTH_PERMISSION_DENIED -> "Bluetooth access needed · Using default mic"
            fb.reason == MicFallbackReason.DISCONNECTED_WHILE_PAUSED -> "${fb.savedName} disconnected · Will resume on default mic"
            fb.reason == MicFallbackReason.DISCONNECTED_MID_RECORDING -> "${fb.savedName} disconnected · Using default mic"
            else -> "${fb.savedName} unavailable · Using default mic"
        }
    }

    private fun refreshLiveNotificationLocked(
        courseName: String,
        isPaused: Boolean,
        elapsedMs: Long
    ) {
        // Notification presentation is optional; a failed OEM/SystemUI update must
        // never abort an active capture or a successful recorder.resume().
        runCatching {
            val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(
                notificationIdFor(this),
                buildNotification(
                    courseName = courseName,
                    isPaused = isPaused,
                    elapsedMs = elapsedMs,
                    fallbackSubtitle = _state.value.micFallbackNotice
                )
            )
        }.onFailure { Log.w(TAG, "Could not refresh recording notification", it) }
    }

    private fun startCheckpointLoop() {
        checkpointJob?.cancel()
        checkpointJob = scope.launch(Dispatchers.IO) {
            while (true) {
                delay(10_000)
                val keepGoing = lifecycleLock.withLock {
                    val cur = _state.value
                    val rec = cur.activeRecording
                    if (!cur.isRecording || rec == null) return@withLock false
                    RecordingFailsafe.saveCheckpoint(filesDir, rec.id, activeOutputPath ?: rec.filePath,
                        currentElapsedMsLocked(cur.isPaused))
                    true
                }
                if (!keepGoing) break
            }
        }
    }

    /**
     * Samples live mic amplitude at ~30 fps ONLY while at least one foreground UI
     * subscriber is observing [state]. When the screen is off or the app is in the
     * background (`subscriptionCount == 0`), this coroutine suspends with zero CPU
     * wakeups while MediaRecorder and the system Chronometer continue uninterrupted.
     */
    private fun startTicker() {
        tickerJob?.cancel()
        tickerJob = scope.launch {
            while (true) {
                if (_state.subscriptionCount.value == 0) {
                    _state.subscriptionCount.first { it > 0 }
                }
                val keepGoing = lifecycleLock.withLock {
                    val cur = _state.value
                    if (!cur.isRecording) return@withLock false
                    if (!cur.isPaused) {
                        val elapsed = currentElapsedMsLocked(isPaused = false)
                        val maxAmp = try {
                            (recorder?.maxAmplitude ?: 0) / 32767f
                        } catch (_: Exception) {
                            0f
                        }
                        _state.value = cur.copy(
                            elapsedMs = elapsed,
                            amplitude = maxAmp.coerceIn(0f, 1f)
                        )
                    }
                    true
                }
                if (!keepGoing) break
                delay(33)
            }
        }
    }

    private fun createNotificationChannel() {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Active recording",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "Live recording status and timer"
            setSound(null, null)
            enableVibration(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(
        courseName: String,
        isPaused: Boolean,
        elapsedMs: Long = 0L,
        fallbackSubtitle: String? = null
    ): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val id = _state.value.activeRecording?.id.orEmpty()
        fun command(actionName: String, request: Int) = PendingIntent.getService(
            this, request, Intent(this, RecordingService::class.java).apply {
                action = actionName
                putExtra(EXTRA_RECORDING_ID, id)
                data = Uri.Builder().scheme("lectureshelf-control").authority("capture")
                    .appendPath(id).appendPath(actionName).build()
            }, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = command(ACTION_STOP, 1)
        val pauseIntent = command(ACTION_TOGGLE_PAUSE, 2)
        // Discard is available in-app with an explicit confirmation, not as
        // an irreversible one-tap action on the lock screen.

        val shortChip = if (isPaused) "Paused" else UiFormatters.formatDuration(elapsedMs)
        val contentText = when {
            !fallbackSubtitle.isNullOrBlank() -> fallbackSubtitle
            isPaused -> "Tap Resume to continue"
            else -> "Saving to $courseName"
        }

        // The initial foreground notification must always post immediately while the
        // microphone/route is being prepared. Promotion is only requested for a real take.
        val sdk = Build.VERSION.SDK_INT
        val activeTake = _state.value.isRecording && id.isNotBlank()
        val dismissedThisTake = activeTake && dismissedLiveUpdateId == id
        val platformAllows = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA &&
            RecordingLiveUpdatePolicy.mayCheckPlatform(
                sdk, Build.MANUFACTURER, Build.BRAND, activeTake) && !dismissedThisTake) {
            runCatching {
                val manager = getSystemService(NotificationManager::class.java)
                manager != null && manager.areNotificationsEnabled() &&
                    manager.canPostPromotedNotifications() &&
                    (manager.getNotificationChannel(CHANNEL_ID)?.importance
                        ?: NotificationManager.IMPORTANCE_NONE) > NotificationManager.IMPORTANCE_MIN
            }.getOrDefault(false)
        } else false
        val route = RecordingLiveUpdatePolicy.route(sdk, Build.MANUFACTURER, Build.BRAND,
            activeTake, platformAllows, dismissedThisTake)

        fun baseBuilder(colorized: Boolean, body: String = contentText, showWhen: Boolean = true) =
            Notification.Builder(this, CHANNEL_ID)
                .setContentTitle(if (isPaused) "Paused • $courseName" else "Recording • $courseName")
                .setContentText(body)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setColor(0xFFB3261E.toInt())
                .setColorized(colorized)
                .setCategory(Notification.CATEGORY_PROGRESS)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setShowWhen(showWhen)
                .setWhen(System.currentTimeMillis() - elapsedMs.coerceAtLeast(0L))
                .setUsesChronometer(RecordingLiveUpdatePolicy.useChronometer(isPaused))
                .setContentIntent(openIntent)
                .addAction(
                    Notification.Action.Builder(
                        Icon.createWithResource(
                            this,
                            if (isPaused) R.drawable.ic_notif_resume else R.drawable.ic_notif_pause
                        ),
                        if (isPaused) "Resume" else "Pause",
                        pauseIntent
                    ).build()
                )
                .addAction(
                    Notification.Action.Builder(
                        Icon.createWithResource(this, R.drawable.ic_notif_stop),
                        "Stop",
                        stopIntent
                    ).build()
                )

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA && route == RecordingLiveUpdatePolicy.Route.AndroidLiveUpdate) {
            // API 36 supports requesting promotion via the documented Bundle extra.
            // Do NOT set FLAG_PROMOTED_ONGOING: SystemUI alone decides eligibility.
            // No synthetic progress bar or custom RemoteViews; capture has no known end.
            val live = runCatching {
                val body = if (isPaused) {
                    "Paused at ${UiFormatters.formatDuration(elapsedMs)} · $contentText"
                } else contentText
                val builder = baseBuilder(colorized = false, body = body, showWhen = !isPaused)
                    .addExtras(Bundle().apply {
                        putBoolean(RecordingLiveUpdatePolicy.REQUEST_PROMOTED_ONGOING, true)
                    })
                    .setDeleteIntent(command(ACTION_DISMISS_LIVE_UPDATE, 3))
                RecordingLiveUpdatePolicy.platformCriticalText(isPaused)?.let { builder.setShortCriticalText(it) }
                builder.build().takeIf { it.hasPromotableCharacteristics() }
            }.onFailure { Log.w(TAG, "Live Update unavailable; using normal notification", it) }.getOrNull()
            if (live != null) return live
        }

        // Preserve the exact existing HyperOS Focus UI (including its private extras,
        // palette, quick actions, and legacy promotion marker). Older Android and
        // unavailable/disabled platform promotion retain a normal foreground notification.
        val builder = baseBuilder(colorized = true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA && route == RecordingLiveUpdatePolicy.Route.XiaomiFocus) {
            runCatching {
                builder.addExtras(Bundle().apply {
                    putBoolean(RecordingLiveUpdatePolicy.REQUEST_PROMOTED_ONGOING, true)
                })
                builder.setShortCriticalText(shortChip)
            }.onFailure { Log.w(TAG, "HyperOS chip extension unavailable", it) }
        }
        runCatching {
            builder.addExtras(
                buildHyperOsFocusExtras(
                    courseName = courseName,
                    isPaused = isPaused,
                    elapsedMs = elapsedMs,
                    pauseIntent = pauseIntent,
                    stopIntent = stopIntent
                )
            )
        }.onFailure { Log.w(TAG, "Focus extension unavailable; using normal notification", it) }
        val notification = builder.build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA && route == RecordingLiveUpdatePolicy.Route.XiaomiFocus) {
            // Existing Xiaomi-only compatibility behavior. Never set this flag for stock Android.
            notification.flags = notification.flags or Notification.FLAG_PROMOTED_ONGOING
        }
        return notification
    }

    private fun buildHyperOsFocusExtras(
        courseName: String,
        isPaused: Boolean,
        elapsedMs: Long,
        pauseIntent: PendingIntent,
        stopIntent: PendingIntent
    ): Bundle {
        val now = System.currentTimeMillis()
        val timerWhen = now - elapsedMs
        val timerType = if (isPaused) 2 else 1
        val title = if (isPaused) "Paused • $courseName" else "Recording • $courseName"
        val content = if (isPaused) "Tap Resume to continue" else UiFormatters.formatDuration(elapsedMs)

        val picIcon = Icon.createWithResource(this, R.mipmap.ic_launcher_round)
        val picsBundle = Bundle().apply {
            putParcelable("miui.focus.pic_1", picIcon)
            putParcelable("miui.focus.pic_2", picIcon)
        }

        val pauseAction = Notification.Action.Builder(
            Icon.createWithResource(
                this,
                if (isPaused) R.drawable.ic_notif_resume else R.drawable.ic_notif_pause
            ),
            if (isPaused) "Resume" else "Pause",
            pauseIntent
        ).addExtras(
            Bundle().apply {
                putString("icon_name", if (isPaused) "action_restart" else "action_pause")
            }
        ).build()

        val stopAction = Notification.Action.Builder(
            Icon.createWithResource(this, R.drawable.ic_notif_stop),
            "Stop",
            stopIntent
        ).addExtras(
            Bundle().apply {
                putString("icon_name", "action_done")
            }
        ).build()

        val actionsBundle = Bundle().apply {
            putParcelable("miui.focus.action_1", pauseAction)
            putParcelable("miui.focus.action_2", stopAction)
        }

        val timerInfo = JSONObject().apply {
            put("timerType", timerType)
            put("timerWhen", timerWhen)
            put("timerSystemCurrent", now)
        }

        val bigIslandArea = JSONObject().apply {
            put(
                "imageTextInfoLeft",
                JSONObject().apply {
                    put("type", 1)
                    put(
                        "picInfo",
                        JSONObject().apply {
                            put("type", 2)
                            put("pic", "voiceWaveSmall")
                            put("loop", !isPaused)
                            put("autoplay", !isPaused)
                        }
                    )
                    put(
                        "textInfo",
                        JSONObject().apply {
                            put("title", courseName)
                            put("content", if (isPaused) "Paused" else "Recording")
                        }
                    )
                }
            )
            put(
                "sameWidthDigitInfo",
                JSONObject().apply {
                    put("timerInfo", timerInfo)
                }
            )
        }

        val smallIslandArea = JSONObject().apply {
            put(
                "picInfo",
                if (!isPaused) {
                    JSONObject().apply {
                        put("type", 2)
                        put("pic", "voiceWaveSmall")
                        put("loop", true)
                        put("autoplay", true)
                    }
                } else {
                    JSONObject().apply {
                        put("type", 1)
                        put("pic", "miui.focus.pic_2")
                    }
                }
            )
        }

        val paramIsland = JSONObject().apply {
            put("islandPriority", 1)
            put("islandTimeout", if (isPaused) 600 else 43200)
            put("islandProperty", 2)
            put("bigIslandArea", bigIslandArea)
            put("smallIslandArea", smallIslandArea)
        }

        val actionsArray = JSONArray().apply {
            put(JSONObject().put("type", 0).put("action", "miui.focus.action_1"))
            put(JSONObject().put("type", 0).put("action", "miui.focus.action_2"))
        }

        val animTextInfo = JSONObject().apply {
            put(
                "animIconInfo",
                JSONObject().apply {
                    put("number", 0)
                    put("src", "voiceWaveBig")
                    put("loop", !isPaused)
                    put("type", 1)
                    put("autoplay", !isPaused)
                }
            )
            put("title", title)
            put("content", content)
            put("timerInfo", timerInfo)
        }

        val paramV2 = JSONObject().apply {
            put("protocol", 1)
            put("business", "audio_recording")
            put("notifyId", "${packageName}100")
            put("scene", "recorder")
            put("title", title)
            put("content", content)
            put("timerType", timerType)
            put("timerWhen", timerWhen)
            put("timerSystemCurrent", now)
            put("updatable", true)
            put("enableFloat", false)
            put("showSmallIcon", false)
            put("islandFirstFloat", false)
            put("param_island", paramIsland)
            put("animTextInfo", animTextInfo)
            put("actions", actionsArray)
        }

        val rootParam = JSONObject().apply {
            put("protocol", 1)
            put("scene", "recorder")
            put("title", title)
            put("content", content)
            put("timerType", timerType)
            put("timerWhen", timerWhen)
            put("timerSystemCurrent", now)
            put("updatable", true)
            put("enableFloat", false)
            put("showSmallIcon", false)
            put("param_v2", paramV2)
        }

        val rvBar = buildFocusRemoteViews(
            R.layout.focus_notification_bar,
            courseName,
            isPaused,
            elapsedMs,
            pauseIntent,
            stopIntent
        )
        val rvBarNight = buildFocusRemoteViews(
            R.layout.focus_notification_bar_night,
            courseName,
            isPaused,
            elapsedMs,
            pauseIntent,
            stopIntent
        )

        return Bundle().apply {
            putParcelable("miui.focus.rvBar", rvBar)
            putParcelable("miui.focus.rvBarNight", rvBarNight)
            putBundle("miui.focus.pics", picsBundle)
            putBundle("miui.focus.actions", actionsBundle)
            putString("miui.focus.param", rootParam.toString())
            putParcelable("miui.focus.pic_ticker", picIcon)
            putParcelable("miui.focus.pic_ticker_dark", picIcon)
            putStringArray(
                "miui.focus.ticker",
                arrayOf(if (isPaused) "Paused - $courseName" else "Recording - $courseName")
            )
            putInt("miui.focus.tickerAutoClose", 0)
        }
    }

    private fun buildFocusRemoteViews(
        layoutRes: Int,
        courseName: String,
        isPaused: Boolean,
        elapsedMs: Long,
        pauseIntent: PendingIntent,
        stopIntent: PendingIntent
    ): RemoteViews {
        val rv = RemoteViews(packageName, layoutRes)
        rv.setTextViewText(R.id.focus_title, courseName)
        rv.setTextViewText(R.id.focus_status, if (isPaused) "Paused" else "Recording")
        rv.setChronometer(
            R.id.focus_chronometer,
            SystemClock.elapsedRealtime() - elapsedMs,
            "%s",
            !isPaused
        )
        rv.setTextViewText(R.id.focus_btn_pause, if (isPaused) "Resume" else "Pause")
        rv.setOnClickPendingIntent(R.id.focus_btn_pause, pauseIntent)
        rv.setOnClickPendingIntent(R.id.focus_btn_stop, stopIntent)
        return rv
    }

    override fun onDestroy() {
        val active = lifecycleLock.withLock {
            _state.value.isRecording || startJob?.isActive == true
        }
        if (active) {
            stopInternal()
        }
        lifecycleLock.withLock {
            releaseAudioRoutingLocked()
            recorder?.release()
            recorder = null
            if (activeInstance === this) {
                activeInstance = null
            }
        }
        startJob?.cancel()
        disconnectWatchdogJob?.cancel()
        tickerJob?.cancel()
        checkpointJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "RecordingService"
        private const val CHANNEL_ID = "class_recorder_live_v2"
        private const val DISCONNECT_STALL_TIMEOUT_MS = 3_000L

        private val finalizationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        @Volatile
        private var activeInstance: RecordingService? = null
        @Volatile
        private var crashHandlerInstalled = false

        fun notificationIdFor(context: Context): Int =
            1001 + (context.packageName.hashCode() and 0x1FF)

        const val ACTION_START = "com.ryno.classrecorder.ACTION_START"
        const val ACTION_STOP = "com.ryno.classrecorder.ACTION_STOP"
        const val ACTION_DISCARD = "com.ryno.classrecorder.ACTION_DISCARD"
        const val ACTION_TOGGLE_PAUSE = "com.ryno.classrecorder.ACTION_TOGGLE_PAUSE"
        private const val ACTION_DISMISS_LIVE_UPDATE = "com.ryno.classrecorder.ACTION_DISMISS_LIVE_UPDATE"
        const val EXTRA_COURSE_JSON = "course_json"
        private const val EXTRA_RECORDING_ID = "expected_recording_id"

        private val _state = MutableStateFlow(RecorderState())
        val state = _state.asStateFlow()

        private val _finishedEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        val finishedEvents = _finishedEvents.asSharedFlow()

        private val _recorderEvents = MutableSharedFlow<String>(extraBufferCapacity = 4)
        val recorderEvents = _recorderEvents.asSharedFlow()

        fun start(context: Context, courseJson: String = "{}") {
            val intent = Intent(context, RecordingService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_COURSE_JSON, courseJson)
            }
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (e: SecurityException) {
                Log.w(TAG, "Microphone permission or foreground access revoked", e)
                _recorderEvents.tryEmit("Microphone access is off. Open LectureShelf to allow it.")
            } catch (e: IllegalStateException) {
                Log.e(TAG, "Failed to start RecordingService in foreground", e)
                _recorderEvents.tryEmit("Can't start recording in the background. Open LectureShelf to start.")
            }
        }

        /**
         * Called on IO. Serialize the DB write and the published metadata with stop/discard,
         * pause and the ticker. Never reconfigure the active recorder or move its open file.
         * A picker opened on take A cannot modify take B, even if its service is reused.
         */
        internal fun assignActiveRecordingCourse(recordingId: String, course: CourseSlot?, slot: String): Boolean {
            val service = activeInstance ?: return false
            return service.lifecycleLock.withLock {
                val state = _state.value
                val record = state.activeRecording
                if (activeInstance !== service || !state.isRecording || record == null || record.id != recordingId)
                    return@withLock false
                val selectionSlot = if (course == null) "" else slot
                val response = JSONObject(RustCore.assignActiveRecordingCourse(
                    recordingId, course?.name, course?.teacher.orEmpty(), course?.room.orEmpty(), selectionSlot
                ))
                check(response.optBoolean("ok")) { "Could not save the recording class" }
                val assigned = record.copy(courseName = course?.name ?: "Uncategorized",
                    teacher = course?.teacher.orEmpty(), room = course?.room.orEmpty(), slot = selectionSlot)
                _state.value = state.copy(activeRecording = assigned)
                service.refreshLiveNotificationLocked(assigned.courseName, state.isPaused,
                    service.currentElapsedMsLocked(state.isPaused))
                true
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, RecordingService::class.java).apply {
                action = ACTION_STOP
                state.value.activeRecording?.id?.let { putExtra(EXTRA_RECORDING_ID, it) }
            }
            try {
                context.startService(intent)
            } catch (e: IllegalStateException) {
                val instance = activeInstance
                if (instance != null) {
                    instance.stopInternal()
                } else {
                    Log.w(TAG, "stop() ignored: service not running and background start disallowed", e)
                }
            }
        }

        fun discard(context: Context) {
            val intent = Intent(context, RecordingService::class.java).apply {
                action = ACTION_DISCARD
                state.value.activeRecording?.id?.let { putExtra(EXTRA_RECORDING_ID, it) }
            }
            try {
                context.startService(intent)
            } catch (e: IllegalStateException) {
                val instance = activeInstance
                if (instance != null) {
                    instance.discardInternal()
                } else {
                    Log.w(TAG, "discard() ignored: service not running and background start disallowed", e)
                }
            }
        }

        fun togglePause(context: Context) {
            val intent = Intent(context, RecordingService::class.java).apply {
                action = ACTION_TOGGLE_PAUSE
                state.value.activeRecording?.id?.let { putExtra(EXTRA_RECORDING_ID, it) }
            }
            try {
                context.startService(intent)
            } catch (e: IllegalStateException) {
                val instance = activeInstance
                if (instance != null) {
                    instance.togglePauseInternal()
                } else {
                    Log.w(TAG, "togglePause() ignored: service not running and background start disallowed", e)
                }
            }
        }
    }
}
