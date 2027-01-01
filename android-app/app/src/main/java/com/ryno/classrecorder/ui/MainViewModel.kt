package com.ryno.classrecorder.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.ryno.classrecorder.core.AppDefaults
import com.ryno.classrecorder.core.AppRecordingBridge
import com.ryno.classrecorder.core.AppUpdateInfo
import com.ryno.classrecorder.core.AppUpdater
import com.ryno.classrecorder.core.CourseSlot
import com.ryno.classrecorder.core.CurrentClassMatch
import com.ryno.classrecorder.core.ExportProgress
import com.ryno.classrecorder.core.ExportResult
import com.ryno.classrecorder.core.InstallLaunchResult
import com.ryno.classrecorder.core.JsonModels
import com.ryno.classrecorder.core.McpStatus
import com.ryno.classrecorder.core.MicrophonePreferences
import com.ryno.classrecorder.core.PromotionGrant
import com.ryno.classrecorder.core.RecordingLiveUpdatePolicy
import com.ryno.classrecorder.core.RecordingExporter
import com.ryno.classrecorder.core.RecordingFailsafe
import com.ryno.classrecorder.core.RecordingMerger
import com.ryno.classrecorder.core.RecordingRecord
import com.ryno.classrecorder.core.RustCore
import com.ryno.classrecorder.core.UnifiedSchedule
import com.ryno.classrecorder.core.UpdateCheckResult
import com.ryno.classrecorder.core.audio.AudioInputDevice
import com.ryno.classrecorder.core.audio.AudioInputMatcher
import com.ryno.classrecorder.core.audio.AudioInputSelection
import com.ryno.classrecorder.core.audio.MicUiSnapshot
import com.ryno.classrecorder.service.AndroidAudioInputMonitor
import com.ryno.classrecorder.service.RecordingService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import com.ryno.classrecorder.ui.screens.CaptureMarks
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URI
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

enum class ExportFormat {
    ZIP,
    SINGLE_AUDIO
}

sealed interface ExportTarget {
    data object All : ExportTarget
    data class Course(val courseName: String) : ExportTarget
    data class Selected(val ids: Set<String>) : ExportTarget
}

data class AppUpdateState(
    val currentVersion: String = "0.0.0",
    val isChecking: Boolean = false,
    val availableUpdate: AppUpdateInfo? = null,
    val downloadProgress: Int? = null,
    val downloadedApkPath: String? = null,
    val upToDateChecked: Boolean = false
)

data class MainUiState(
    val schedule: UnifiedSchedule? = null,
    val currentClass: CurrentClassMatch? = null,
    val selectedCourseOverride: CourseSlot? = null,
    val recordings: List<RecordingRecord> = emptyList(),
    val recordingsLoaded: Boolean = false,
    val mcpStatus: McpStatus = McpStatus(false, AppDefaults.MCP_PORT, emptyList()),
    val lanIp: String = "127.0.0.1",
    val scheduleSourceInput: String = AppDefaults.SCHEDULE_URL,
    val filenameTemplate: String = AppDefaults.FILENAME_TEMPLATE,
    val dateFormat: String = AppDefaults.DATE_FORMAT,
    val themeMode: DshThemeMode = DshThemeMode.SYSTEM,
    val accentId: String = "mist",
    val micState: MicUiSnapshot = MicUiSnapshot(),
    val isSyncing: Boolean = false,
    val isCombining: Boolean = false,
    val exportProgress: ExportProgress? = null,
    val updateState: AppUpdateState = AppUpdateState(),
    val statusMessage: String? = null
)

class MainViewModel(
    application: Application,
    private val savedStateHandle: SavedStateHandle
) : AndroidViewModel(application) {

    private val _ui = MutableStateFlow(
        run {
            val (savedMode, savedAccent) = AppearancePreferences.load(application)
            val currentVersion = AppUpdater.currentVersionName(application)
            val initialMic = buildMicSnapshot(application)
            MainUiState(
                themeMode = savedMode,
                accentId = savedAccent,
                micState = initialMic,
                updateState = AppUpdateState(currentVersion = currentVersion)
            )
        }
    )
    val ui = _ui.asStateFlow()

    val selectedTab: StateFlow<Int> = savedStateHandle.getStateFlow(
        KEY_SELECTED_TAB,
        migrateLegacyTab(savedStateHandle.get<Int>("selected_tab"))
    )

    fun selectTab(index: Int) {
        val clamped = clampTabIndex(index)
        if (savedStateHandle.get<Int>(KEY_SELECTED_TAB) != clamped) {
            savedStateHandle[KEY_SELECTED_TAB] = clamped
        }
    }

    val recorderState = RecordingService.state

    private val recordingDataGate = RecordingDataGate()
    private val lastSeenDataVersion = AtomicLong(-1L)
    private val exportBusy = AtomicBoolean(false)
    private val updateCheckBusy = AtomicBoolean(false)
    private val updateDownloadBusy = AtomicBoolean(false)
    private val mcpToggleBusy = AtomicBoolean(false)

    private val assistantPreferences by lazy {
        getApplication<Application>().getSharedPreferences("assistant_access", Context.MODE_PRIVATE)
    }

    private val schedulePreferences by lazy {
        getApplication<Application>().getSharedPreferences("schedule_preferences", Context.MODE_PRIVATE)
    }

    init {
        val ctx = getApplication<Application>()
        AppRecordingBridge.ensureCoreInitialized(ctx)

        if (RecordingLiveUpdatePolicy.isXiaomiFamily(android.os.Build.MANUFACTURER, android.os.Build.BRAND) &&
            PromotionGrant.isShizukuReady() && PromotionGrant.hasPermission(ctx)) {
            viewModelScope.launch(Dispatchers.IO) {
                val ok = PromotionGrant.request(ctx, enable = true)
                android.util.Log.i("ClassRecorderPromo", "promotion granted=$ok")
            }
        }

        viewModelScope.launch {
            RecordingService.finishedEvents.collect {
                refreshAll()
                refreshAudioInputs()
            }
        }

        viewModelScope.launch {
            RecordingService.recorderEvents.collect { msg ->
                _ui.update { it.copy(statusMessage = msg) }
            }
        }

        viewModelScope.launch(Dispatchers.IO) {
            // Safely clean up any legacy MCP auth/bind preferences from prior builds
            runCatching {
                val legacyPrefs = ctx.getSharedPreferences("mcp_preferences", Context.MODE_PRIVATE)
                if (legacyPrefs.all.isNotEmpty()) {
                    legacyPrefs.edit().clear().apply()
                }
            }
            // Keep the established first-run default, but never override an explicit Off.
            runCatching {
                AssistantAccessGate.restore(
                    readChoice = { assistantPreferences.getBoolean("allowed", true) },
                    apply = { applyAssistantAccess(it, AppDefaults.MCP_PORT) }
                )
            }.onFailure { android.util.Log.w("LectureShelf", "Assistant access restore failed", it) }

            try {
                val recovered = recordingDataGate.finishStartupRecovery {
                    val activeId = RecordingService.state.value.activeRecording?.id
                    RecordingFailsafe.recoverOrphanedRecordings(ctx, activeId)
                }
                if (recovered > 0) {
                    val suffix = if (recovered == 1) "recording" else "recordings"
                    _ui.update { it.copy(statusMessage = "Recovered $recovered interrupted $suffix") }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                android.util.Log.w("LectureShelf", "Startup recording recovery failed", e)
                showMessage("Couldn't check interrupted recordings. Your saved library is still available.")
            }
            refreshAll()
        }
        checkForUpdates(manual = false)
    }

    private fun parseCoreJson(raw: String): JSONObject? = runCatching { JSONObject(raw) }.getOrNull()

    private fun buildMicSnapshot(context: Context): MicUiSnapshot {
        val selection = MicrophonePreferences.load(context)
        val devices = AndroidAudioInputMonitor.queryInputDevices(context)
        val hasBtPerm = AndroidAudioInputMonitor.hasBluetoothConnectPermission(context)
        val activeState = AudioInputMatcher.resolveIdleState(selection, devices, hasBtPerm)
        return MicUiSnapshot(
            selection = selection,
            availableDevices = devices,
            activeState = activeState,
            hasBluetoothConnectPermission = hasBtPerm
        )
    }

    fun refreshAudioInputs() {
        val nextMic = buildMicSnapshot(getApplication())
        _ui.update { prev ->
            if (prev.micState == nextMic) prev else prev.copy(micState = nextMic)
        }
    }

    fun selectAutoMicrophone() {
        val ctx = getApplication<Application>()
        MicrophonePreferences.save(ctx, AudioInputSelection.Auto)
        refreshAudioInputs()
    }

    fun selectMicrophone(device: AudioInputDevice) {
        val ctx = getApplication<Application>()
        MicrophonePreferences.save(ctx, AudioInputSelection.Specific(device.descriptor))
        refreshAudioInputs()
    }

    fun refreshAll() {
        viewModelScope.launch(Dispatchers.IO) {
            recordingDataGate.publishSnapshot { refreshAllLocked() }
        }
    }

    private fun refreshAllLocked() {
        val version = RustCore.getDataVersion()

        val schedObj = parseCoreJson(RustCore.getScheduleJson())
        val schedOk = schedObj?.optBoolean("ok") == true
        val sched = if (schedOk) {
            JsonModels.parseSchedule(schedObj.optJSONObject("data"))
        } else _ui.value.schedule

        val curObj = parseCoreJson(RustCore.getCurrentClassJson())
        val cur = if (curObj?.optBoolean("ok") == true) {
            JsonModels.parseCurrentClass(curObj.optJSONObject("data"))
        } else _ui.value.currentClass

        val recObj = parseCoreJson(RustCore.listRecordings(""))
        val recOk = recObj?.optBoolean("ok") == true
        val recs = if (recOk) {
            JsonModels.parseRecordings(recObj.optJSONArray("data"))
        } else _ui.value.recordings

        val mcpObj = parseCoreJson(RustCore.getMcpStatus())
        val mcp = if (mcpObj?.optBoolean("ok") == true) {
            JsonModels.parseMcpStatus(mcpObj.optJSONObject("data"))
        } else _ui.value.mcpStatus

        val tmplObj = parseCoreJson(RustCore.getFilenameTemplate())
        val savedTmpl = if (tmplObj?.optBoolean("ok") == true) {
            tmplObj.optJSONObject("data")?.optString("template", "").orEmpty()
        } else ""

        val fmtObj = parseCoreJson(RustCore.getDateFormat())
        val savedFmt = if (fmtObj?.optBoolean("ok") == true) {
            fmtObj.optJSONObject("data")?.optString("dateFormat", "").orEmpty()
        } else ""

        val ip = detectLanIp()
        if (schedOk && recOk) {
            lastSeenDataVersion.updateAndGet { maxOf(it, version) }
        }

        _ui.update { prev ->
            prev.copy(
                schedule = sched,
                currentClass = cur,
                recordings = recs,
                recordingsLoaded = prev.recordingsLoaded || recOk,
                mcpStatus = mcp,
                lanIp = ip,
                filenameTemplate = savedTmpl.ifBlank { prev.filenameTemplate.ifBlank { AppDefaults.FILENAME_TEMPLATE } },
                dateFormat = savedFmt.ifBlank { prev.dateFormat.ifBlank { AppDefaults.DATE_FORMAT } },
                scheduleSourceInput = sched?.sourceUrl ?: prev.scheduleSourceInput
            )
        }
    }

    /**
     * Lightweight foreground-only tick invoked while the Activity is STARTED.
     * Skips SQLite recordings/schedule reads unless Rust's atomic `dataVersion` changed,
     * and avoids emitting duplicate states when nothing changed.
     */
    suspend fun refreshForegroundTick() = withContext(Dispatchers.IO) {
        recordingDataGate.publishSnapshot { refreshForegroundLocked() }
    }

    private fun refreshForegroundLocked() {
        val currentVersion = RustCore.getDataVersion()
        val versionChanged = currentVersion != lastSeenDataVersion.get()

        val curObj = parseCoreJson(RustCore.getCurrentClassJson())
        val cur = if (curObj?.optBoolean("ok") == true) {
            JsonModels.parseCurrentClass(curObj.optJSONObject("data"))
        } else _ui.value.currentClass

        val mcpObj = parseCoreJson(RustCore.getMcpStatus())
        val mcp = if (mcpObj?.optBoolean("ok") == true) {
            JsonModels.parseMcpStatus(mcpObj.optJSONObject("data"))
        } else _ui.value.mcpStatus

        var recOk = true
        val recs = if (versionChanged) {
            val recObj = parseCoreJson(RustCore.listRecordings(""))
            recOk = recObj?.optBoolean("ok") == true
            if (recOk) {
                JsonModels.parseRecordings(recObj?.optJSONArray("data"))
            } else _ui.value.recordings
        } else {
            _ui.value.recordings
        }

        var schedOk = true
        val sched = if (versionChanged) {
            val schedObj = parseCoreJson(RustCore.getScheduleJson())
            schedOk = schedObj?.optBoolean("ok") == true
            if (schedOk) {
                JsonModels.parseSchedule(schedObj?.optJSONObject("data"))
            } else _ui.value.schedule
        } else {
            _ui.value.schedule
        }

        if (!versionChanged || (recOk && schedOk)) {
            lastSeenDataVersion.updateAndGet { maxOf(it, currentVersion) }
        }

        _ui.update { prev ->
            val next = prev.copy(
                schedule = sched,
                scheduleSourceInput = if (sched != prev.schedule) {
                    sched?.sourceUrl ?: prev.scheduleSourceInput
                } else prev.scheduleSourceInput,
                currentClass = cur,
                mcpStatus = mcp,
                recordings = recs,
                recordingsLoaded = prev.recordingsLoaded || (versionChanged && recOk)
            )
            if (next == prev) prev else next
        }
    }

    fun refreshLanIp() {
        viewModelScope.launch(Dispatchers.IO) {
            val ip = detectLanIp()
            _ui.update { if (it.lanIp == ip) it else it.copy(lanIp = ip) }
        }
    }

    fun syncSchedule(sourceUrl: String) {
        val trimmed = sourceUrl.trim()
        if (!isValidScheduleSource(trimmed)) {
            showMessage("Enter a valid public https:// schedule URL or 4–32 character share code")
            return
        }
        updateSchedule("Timetable synced", trimmed) { RustCore.syncSchedule(trimmed) }
    }

    private fun isValidScheduleSource(input: String): Boolean {
        if (input.isEmpty()) return false
        if (SHARE_CODE_REGEX.matches(input)) return true
        val uri = runCatching { URI(input) }.getOrNull() ?: return false
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        val rawHost = uri.host?.trim()?.lowercase(Locale.ROOT)?.removePrefix("[")?.removeSuffix("]")
            ?: return false
        if (rawHost.isBlank()) return false
        return !isBlockedHost(rawHost)
    }

    private fun isBlockedHost(host: String): Boolean {
        if (host == "localhost" || host.endsWith(".localhost") || host == "0.0.0.0" ||
            host == "::1" || host == "0:0:0:0:0:0:0:1" || host == "::"
        ) {
            return true
        }
        if (host.contains(':')) {
            val firstGroup = host.substringBefore(':').lowercase(Locale.ROOT)
            if (firstGroup.startsWith("fe8") || firstGroup.startsWith("fe9") ||
                firstGroup.startsWith("fea") || firstGroup.startsWith("feb") ||
                firstGroup.startsWith("fc") || firstGroup.startsWith("fd")
            ) {
                return true
            }
        }
        val parts = host.split('.')
        if (parts.size == 4 && parts.all { p -> p.toIntOrNull()?.let { it in 0..255 } == true }) {
            val a = parts[0].toInt()
            val b = parts[1].toInt()
            if (a == 0 || a == 10 || a == 127) return true
            if (a == 169 && b == 254) return true
            if (a == 172 && b in 16..31) return true
            if (a == 192 && b == 168) return true
        }
        return false
    }

    fun usesPortalSignIn(sourceUrl: String): Boolean =
        schedulePreferences.getString("signed_in_source", null) == sourceUrl

    fun syncSignedInPortal(sourceUrl: String, json: String) {
        updateSchedule("Timetable synced", sourceUrl, signedIn = true) {
            RustCore.importScheduleJson(json, sourceUrl)
        }
    }

    fun importSchedule(uri: Uri) {
        updateSchedule("Timetable imported") {
            val stream = getApplication<Application>().contentResolver.openInputStream(uri)
                ?: throw IOException("Could not open the timetable file")
            val json = stream.bufferedReader().use { reader ->
                val content = StringBuilder()
                val buffer = CharArray(8192)
                while (true) {
                    val count = reader.read(buffer)
                    if (count == -1) break
                    if (content.length + count > 1_048_576) {
                        throw IOException("This timetable file is too large.")
                    }
                    content.append(buffer, 0, count)
                }
                content.toString()
            }
            RustCore.importScheduleJson(json, "")
        }
    }

    private fun updateSchedule(
        successMessage: String,
        sourceUrl: String? = null,
        signedIn: Boolean = false,
        update: () -> String
    ) {
        if (_ui.value.isSyncing) return
        _ui.update {
            it.copy(isSyncing = true, statusMessage = null, scheduleSourceInput = sourceUrl ?: it.scheduleSourceInput)
        }
        viewModelScope.launch(Dispatchers.IO) {
            val result = runCatching { parseCoreJson(update()) }
            val response = result.getOrNull()
            if (response?.optBoolean("ok") == true) {
                if (signedIn) {
                    schedulePreferences.edit().putString("signed_in_source", sourceUrl).apply()
                } else {
                    schedulePreferences.edit().remove("signed_in_source").apply()
                }
                recordingDataGate.publishSnapshot {
                    _ui.update { it.copy(selectedCourseOverride = null, scheduleSourceInput = sourceUrl.orEmpty()) }
                    refreshAllLocked()
                }
                _ui.update { it.copy(isSyncing = false, statusMessage = successMessage) }
            } else {
                val message = response?.optString("error")?.takeIf { it.isNotBlank() }
                    ?: result.exceptionOrNull()?.message ?: "Couldn't update the timetable"
                _ui.update {
                    it.copy(isSyncing = false, statusMessage = message)
                }
            }
        }
    }

    fun clearTimetable() {
        if (_ui.value.isSyncing || recorderState.value.isRecording) return
        _ui.update { it.copy(isSyncing = true, statusMessage = null) }
        viewModelScope.launch(Dispatchers.IO) {
            val result = runCatching { parseCoreJson(RustCore.clearSchedule()) }
            val response = result.getOrNull()
            if (response?.optBoolean("ok") == true) {
                schedulePreferences.edit().remove("signed_in_source").apply()
                recordingDataGate.publishSnapshot {
                    _ui.update {
                        it.copy(schedule = null, currentClass = null, selectedCourseOverride = null,
                            scheduleSourceInput = AppDefaults.SCHEDULE_URL)
                    }
                    refreshAllLocked()
                }
                _ui.update { it.copy(isSyncing = false, statusMessage = "Timetable cleared") }
            } else {
                val error = response?.optString("error")?.takeIf { it.isNotBlank() }
                    ?: "Couldn't clear the timetable"
                _ui.update { it.copy(isSyncing = false, statusMessage = error) }
            }
        }
    }

    fun changeManualClass(change: com.ryno.classrecorder.ui.screens.ManualClassChange, onResult: (String?) -> Unit) {
        // Shares the import busy gate, but never clears the authenticated source preference.
        if (_ui.value.isSyncing) {
            onResult("Wait for the timetable update to finish")
            return
        }
        change.validationError()?.let { onResult(it); return }
        _ui.update { it.copy(isSyncing = true, statusMessage = null) }
        viewModelScope.launch {
            val error = withContext(Dispatchers.IO) {
                val result = runCatching { parseCoreJson(RustCore.changeManualClass(change.toJson())) }
                val response = result.getOrNull()
                if (response?.optBoolean("ok") == true) {
                    // Publish from the same locked snapshot as foreground refresh and imports.
                    recordingDataGate.publishSnapshot { refreshAllLocked() }
                    null
                } else response?.optString("error")?.takeIf { it.isNotBlank() }
                    ?: result.exceptionOrNull()?.message ?: "Couldn't save class"
            }
            _ui.update { it.copy(isSyncing = false,
                statusMessage = if (error == null) {
                    if (change.delete) "Class removed" else "Class saved"
                } else null) }
            onResult(error)
        }
    }

    /** Replace with the explicitly selected, reviewed screenshot timetable. */
    fun replaceScreenshotClasses(changes: List<com.ryno.classrecorder.ui.screens.ManualClassChange>, onResult: (String?) -> Unit) {
        if (_ui.value.isSyncing) {
            onResult("Wait for the timetable update to finish")
            return
        }
        if (changes.isEmpty() || changes.size > 128 || changes.any { it.delete || it.slot != null }) {
            onResult("Select classes to import")
            return
        }
        changes.firstNotNullOfOrNull { it.validationError() }?.let { onResult(it); return }
        _ui.update { it.copy(isSyncing = true, statusMessage = null) }
        viewModelScope.launch {
            val error = withContext(Dispatchers.IO) {
                val result = runCatching {
                    val json = JSONArray().apply { changes.forEach { put(JSONObject(it.toJson())) } }
                    parseCoreJson(RustCore.replaceManualClasses(json.toString()))
                }
                val response = result.getOrNull()
                if (response?.optBoolean("ok") == true) {
                    schedulePreferences.edit().remove("signed_in_source").apply()
                    recordingDataGate.publishSnapshot {
                        _ui.update { it.copy(scheduleSourceInput = AppDefaults.SCHEDULE_URL, selectedCourseOverride = null) }
                        refreshAllLocked()
                    }
                    null
                } else response?.optString("error")?.takeIf { it.isNotBlank() }
                    ?: result.exceptionOrNull()?.message ?: "Couldn't import timetable"
            }
            _ui.update { it.copy(isSyncing = false,
                statusMessage = if (error == null) { if (changes.size == 1) "Imported 1 class" else "Imported ${changes.size} classes" } else null) }
            onResult(error)
        }
    }

    // Keep rapid choices ordered, and capture the ID from the picker, not the current take.
    private val courseAssignmentWrites = kotlinx.coroutines.sync.Mutex()

    fun assignActiveRecordingCourse(recordingId: String, course: CourseSlot?, slot: String = "") {
        viewModelScope.launch {
            courseAssignmentWrites.withLock {
                val saved = try {
                    withContext(Dispatchers.IO) {
                        RecordingService.assignActiveRecordingCourse(recordingId, course, slot)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    android.util.Log.w("LectureShelf", "Recording class assignment failed", e)
                    showMessage("Couldn't change the course for this recording.")
                    return@withLock
                }
                if (saved) refreshAll() else showMessage("That recording has ended.")
            }
        }
    }

    fun selectCourseOverride(course: CourseSlot?) {
        _ui.update { it.copy(selectedCourseOverride = course) }
    }

    private fun recordingStartupReady(): Boolean {
        if (recordingDataGate.startupReady) return true
        showMessage("Checking interrupted recordings. Try again in a moment.")
        return false
    }

    fun startRecording() {
        if (!recordingStartupReady() || recorderState.value.isRecording) return
        val app = getApplication<Application>()
        if (!AndroidAudioInputMonitor.hasRecordAudioPermission(app)) {
            showMessage("Allow microphone access to record.")
            return
        }
        val course = _ui.value.selectedCourseOverride
        val json = if (course != null) {
            JSONObject().apply {
                put("courseName", course.name)
                put("teacher", course.teacher)
                put("room", course.room)
            }.toString()
        } else "{}"
        RecordingService.start(app, json)
    }

    fun startRecordingForCourse(course: CourseSlot, slot: String = "") {
        if (!recordingStartupReady()) return
        if (recorderState.value.isRecording) {
            showMessage("Stop the current recording first.")
            return
        }
        val app = getApplication<Application>()
        if (!AndroidAudioInputMonitor.hasRecordAudioPermission(app)) {
            showMessage("Allow microphone access to record.")
            return
        }
        val json = JSONObject().apply {
            put("courseName", course.name)
            put("teacher", course.teacher)
            put("room", course.room)
            put("slot", slot)
        }.toString()
        _ui.update { it.copy(selectedCourseOverride = course) }
        RecordingService.start(app, json)
    }

    fun stopRecording() {
        RecordingService.stop(getApplication())
    }

    fun discardRecording() {
        RecordingService.discard(getApplication())
    }

    fun togglePause() {
        RecordingService.togglePause(getApplication())
    }

    // Enter on Main so a quick "add mark, add caption" pair reaches SQLite in order.
    private val captureMarkWrites = kotlinx.coroutines.sync.Mutex()

    fun addCaptureMark(id: String, positionMs: Long, caption: String) {
        viewModelScope.launch {
            captureMarkWrites.withLock {
                withContext(Dispatchers.IO) {
                    val stamp = CaptureMarks.formatLine(positionMs, "")
                    val response = parseCoreJson(RustCore.captureMark(id, stamp, CaptureMarks.cleanCaption(caption)))
                    if (response?.optBoolean("ok") != true) {
                        _ui.update { it.copy(statusMessage = response?.optString("error") ?: "Couldn't save timestamped note") }
                    } else {
                        refreshAll()
                    }
                }
            }
        }
    }

    fun updateNotes(id: String, notes: String, tags: List<String>) {
        viewModelScope.launch(Dispatchers.IO) {
            val res = parseCoreJson(RustCore.updateRecordingNotes(id, notes, JSONArray(tags).toString()))
            if (res?.optBoolean("ok") != true) {
                val msg = res?.optString("error")?.ifBlank { null } ?: "Couldn't update notes"
                _ui.update { it.copy(statusMessage = msg) }
            }
            refreshAll()
        }
    }

    fun prepareExport(target: ExportTarget, format: ExportFormat = ExportFormat.ZIP) {
        val request = RecordingExportSelection.prepare(target, format, _ui.value.recordings)
        if (request == null) savedStateHandle.remove<ArrayList<String>>(RecordingExportSelection.SAVED_KEY)
        else savedStateHandle[RecordingExportSelection.SAVED_KEY] = request.encode()
    }

    fun exportSingleRecording(recording: RecordingRecord, destUri: Uri, onComplete: () -> Unit = {}) {
        if (!exportBusy.compareAndSet(false, true)) return
        viewModelScope.launch(Dispatchers.IO) {
            var completed = false
            try {
                _ui.update {
                    it.copy(
                        exportProgress = ExportProgress(
                            completedFiles = 0,
                            totalFiles = 1,
                            currentCourse = recording.courseName.ifBlank { "Uncategorized" }
                        )
                    )
                }
                val result = RecordingExporter.exportSingleAudioToUri(
                    context = getApplication(),
                    destUri = destUri,
                    recording = recording,
                    onProgress = { progress ->
                        _ui.update { it.copy(exportProgress = progress) }
                    }
                )
                val msg = formatExportResultMessage(result)
                _ui.update { it.copy(exportProgress = null, statusMessage = msg) }
                completed = result is ExportResult.Success
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                _ui.update { it.copy(statusMessage = e.message ?: "Export failed") }
            } finally {
                _ui.update { it.copy(exportProgress = null) }
                exportBusy.set(false)
            }
            if (completed) {
                withContext(Dispatchers.Main.immediate) { onComplete() }
            }
        }
    }

    fun exportRecordings(destUri: Uri, onComplete: () -> Unit = {}) {
        if (!exportBusy.compareAndSet(false, true)) return
        val request = RecordingExportSelection.decode(
            savedStateHandle.remove<ArrayList<String>>(RecordingExportSelection.SAVED_KEY)
        )
        if (request == null) {
            exportBusy.set(false)
            _ui.update { it.copy(statusMessage = "Select the recordings again to export them.") }
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            var completed = false
            try {
                val allRecordings = _ui.value.recordings.ifEmpty {
                    val recObj = parseCoreJson(RustCore.listRecordings(""))
                    if (recObj?.optBoolean("ok") == true) {
                        JsonModels.parseRecordings(recObj.optJSONArray("data"))
                    } else emptyList()
                }
                val recordings = request.resolve(allRecordings)
                    ?: throw IOException("Selected recordings changed. Choose them again to export.")
                _ui.update { it.copy(exportProgress = ExportProgress(0, recordings.size)) }
                val result = if (request.format == ExportFormat.SINGLE_AUDIO) {
                    RecordingExporter.exportSingleAudioToUri(
                        context = getApplication(),
                        destUri = destUri,
                        recording = recordings.first(),
                        onProgress = { progress ->
                            _ui.update { it.copy(exportProgress = progress) }
                        }
                    )
                } else {
                    RecordingExporter.exportToUri(
                        context = getApplication(),
                        destUri = destUri,
                        recordings = recordings,
                        onProgress = { progress ->
                            _ui.update { it.copy(exportProgress = progress) }
                        }
                    )
                }
                val msg = formatExportResultMessage(result)
                _ui.update { it.copy(exportProgress = null, statusMessage = msg) }
                completed = result is ExportResult.Success
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                _ui.update { it.copy(statusMessage = e.message ?: "Export failed") }
            } finally {
                _ui.update { it.copy(exportProgress = null) }
                exportBusy.set(false)
            }
            if (completed) {
                withContext(Dispatchers.Main.immediate) { onComplete() }
            }
        }
    }

    private fun formatExportResultMessage(result: ExportResult): String = when (result) {
        is ExportResult.Success -> {
            val singleName = result.exportedFileName
            if (!singleName.isNullOrBlank()) {
                "Exported $singleName"
            } else {
                val unit = if (result.exportedCount == 1) "recording" else "recordings"
                if (result.missingCount > 0) {
                    "Exported ${result.exportedCount} $unit to ZIP (${result.missingCount} missing)"
                } else {
                    "Exported ${result.exportedCount} $unit to ZIP"
                }
            }
        }
        is ExportResult.Failure -> result.message
    }

    fun deleteRecording(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val res = parseCoreJson(RustCore.deleteRecording(id))
            if (res?.optBoolean("ok") != true) {
                val msg = res?.optString("error")?.ifBlank { null } ?: "Couldn't delete recording"
                _ui.update { it.copy(statusMessage = msg) }
            }
            refreshAll()
        }
    }

    fun deleteRecordings(ids: Collection<String>) {
        val uniqueIds = ids.distinct()
        if (uniqueIds.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            var failedCount = 0
            var lastError: String? = null
            for (id in uniqueIds) {
                val res = parseCoreJson(RustCore.deleteRecording(id))
                if (res?.optBoolean("ok") != true) {
                    failedCount++
                    lastError = res?.optString("error")?.ifBlank { null }
                }
            }
            refreshAll()
            if (failedCount > 0) {
                val msg = if (failedCount == uniqueIds.size && lastError != null) {
                    lastError
                } else {
                    "Couldn't delete $failedCount of ${uniqueIds.size} recordings"
                }
                _ui.update { it.copy(statusMessage = msg) }
            }
        }
    }

    fun combineRecordings(
        orderedRecords: List<RecordingRecord>,
        deleteOriginals: Boolean,
        onSuccess: () -> Unit = {}
    ) {
        if (!recordingStartupReady()) return
        if (orderedRecords.size < 2 || _ui.value.isCombining ||
            orderedRecords.any { it.status != "completed" } ||
            orderedRecords.distinctBy { it.id }.size != orderedRecords.size) return
        _ui.update { it.copy(isCombining = true, statusMessage = null) }
        viewModelScope.launch(Dispatchers.IO) {
            val ctx = getApplication<Application>()
            var preparedId: String? = null
            var ownedId: String? = null
            try {
                AppRecordingBridge.ensureCoreInitialized(ctx)
                val primary = orderedRecords.firstOrNull {
                    it.courseName.isNotBlank() && it.courseName != "Uncategorized"
                } ?: orderedRecords.first()

                val overrideJson = JSONObject().apply {
                    put("courseName", primary.courseName)
                    put("teacher", primary.teacher)
                    put("room", primary.room)
                    put("slot", primary.slot)
                }.toString()

                val destRec = com.ryno.classrecorder.core.CaptureOwnership.prepare {
                    val prepObj = parseCoreJson(RustCore.prepareRecording(overrideJson))
                    if (prepObj?.optBoolean("ok", false) != true) {
                        throw IOException(prepObj?.optString("error")?.ifBlank { null } ?: "Failed to prepare combined recording")
                    }
                    JsonModels.parseRecording(prepObj.getJSONObject("data"))
                } ?: throw IOException("Failed to prepare combined recording")
                ownedId = destRec.id
                preparedId = destRec.id

                val layout = RecordingMerger.mergeWithLayout(
                    inputs = orderedRecords.map { File(it.filePath) },
                    outputFile = File(destRec.filePath)
                )

                val mergedNotes = RecordingMerger.mergeNotes(orderedRecords, layout.offsetsMs)
                val mergedTags = RecordingMerger.mergeTags(orderedRecords)
                RecordingMerger.commitBeforeSourceDeletion(
                    complete = {
                        RecordingFailsafe.completeWithRetry(ctx, destRec.id, layout.durationMs).also { ok ->
                            // Pending completion has a valid output to replay; don't remove it.
                            if (!ok) preparedId = null
                        }
                    },
                    persistNotes = {
                        (mergedNotes.isBlank() && mergedTags.isEmpty()) ||
                            parseCoreJson(RustCore.updateRecordingNotes(destRec.id, mergedNotes, JSONArray(mergedTags).toString()))?.optBoolean("ok") == true
                    },
                    onCommitted = {
                        // Never roll back the destination after deletion of any source may have begun.
                        preparedId = null
                    }
                )
                var failedDeletes = 0
                if (deleteOriginals) {
                    orderedRecords.forEach { rec ->
                        if (rec.id != destRec.id) {
                            val delRes = parseCoreJson(RustCore.deleteRecording(rec.id))
                            if (delRes?.optBoolean("ok") != true) {
                                failedDeletes++
                            }
                        }
                    }
                }

                refreshAll()
                val msg = if (failedDeletes > 0) {
                    "Combined ${orderedRecords.size} recordings, but couldn't delete $failedDeletes originals"
                } else {
                    "Combined ${orderedRecords.size} recordings"
                }
                _ui.update {
                    it.copy(
                        isCombining = false,
                        statusMessage = msg
                    )
                }
                withContext(Dispatchers.Main) { onSuccess() }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                preparedId?.let { runCatching { RustCore.deleteRecording(it) } }
                _ui.update {
                    it.copy(
                        isCombining = false,
                        statusMessage = e.message ?: "Couldn't combine recordings"
                    )
                }
            } finally {
                ownedId?.let { com.ryno.classrecorder.core.CaptureOwnership.release(it) }
                _ui.update { it.copy(isCombining = false) }
            }
        }
    }

    private fun applyAssistantAccess(enabled: Boolean, port: Int) {
        val status = parseCoreJson(RustCore.getMcpStatus())
            ?.takeIf { it.optBoolean("ok") }?.optJSONObject("data")
        if (status != null && status.optBoolean("running") == enabled &&
            (!enabled || status.optInt("port") == port)) return
        val raw = if (enabled) RustCore.startMcpServer(port) else RustCore.stopMcpServer()
        val result = parseCoreJson(raw)
        if (result?.optBoolean("ok") != true) {
            throw IOException(result?.optString("error")?.takeIf(String::isNotBlank) ?: "Couldn't change assistant access")
        }
    }

    fun toggleMcpServer(port: Int = AppDefaults.MCP_PORT) {
        if (!mcpToggleBusy.compareAndSet(false, true)) return
        val enabled = !_ui.value.mcpStatus.running
        viewModelScope.launch(Dispatchers.IO) {
            try {
                try {
                    AssistantAccessGate.set(
                        enabled,
                        save = { allow ->
                            if (!assistantPreferences.edit().putBoolean("allowed", allow).commit()) {
                                throw IOException("Couldn’t save assistant access for the next launch")
                            }
                        },
                        apply = { applyAssistantAccess(it, port) }
                    )
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    showMessage(e.message ?: "Couldn't change assistant access")
                }
                val ip = detectLanIp()
                _ui.update { it.copy(lanIp = ip) }
                refreshForegroundTick()
            } finally {
                mcpToggleBusy.set(false)
            }
        }
    }

    // UI save/reset events arrive on main; enqueue both preference writes together in submission order.
    private val filenameWrites = Dispatchers.IO.limitedParallelism(1)
    fun saveFilenameTemplate(template: String, dateFormat: String) {
        val cappedTemplate = template.trim().take(MAX_FILENAME_TEMPLATE_LENGTH)
        val cleanDateFormat = com.ryno.classrecorder.ui.screens.RecordingNames.dateFormat(dateFormat)
        viewModelScope.launch(filenameWrites) {
            val tmplRes = parseCoreJson(RustCore.setFilenameTemplate(cappedTemplate))
            val fmtRes = parseCoreJson(RustCore.setDateFormat(cleanDateFormat))
            if (tmplRes?.optBoolean("ok") == true && fmtRes?.optBoolean("ok") == true) {
                _ui.update {
                    it.copy(
                        filenameTemplate = cappedTemplate.ifBlank { AppDefaults.FILENAME_TEMPLATE },
                        dateFormat = cleanDateFormat.ifBlank { AppDefaults.DATE_FORMAT },
                        statusMessage = "Filename format saved"
                    )
                }
            } else {
                val err = tmplRes?.takeIf { !it.optBoolean("ok") }?.optString("error")?.ifBlank { null }
                    ?: fmtRes?.takeIf { !it.optBoolean("ok") }?.optString("error")?.ifBlank { null }
                    ?: "Couldn't save filename format"
                _ui.update { it.copy(statusMessage = err) }
            }
        }
    }

    fun setThemeMode(mode: DshThemeMode) {
        AppearancePreferences.saveThemeMode(getApplication(), mode)
        _ui.update { it.copy(themeMode = mode) }
    }

    fun setAccentId(accentId: String) {
        val valid = AppearancePreferences.parseAccentId(accentId)
        AppearancePreferences.saveAccentId(getApplication(), valid)
        _ui.update { it.copy(accentId = valid) }
    }

    fun checkForUpdates(manual: Boolean = true) {
        if (updateDownloadBusy.get() || !updateCheckBusy.compareAndSet(false, true)) return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val currentVersion = _ui.value.updateState.currentVersion
                _ui.update { it.copy(updateState = it.updateState.copy(isChecking = true)) }
                when (val res = AppUpdater.checkForUpdate(currentVersion)) {
                    is UpdateCheckResult.UpdateAvailable -> {
                        _ui.update {
                            val versionChanged = res.update.versionTag != it.updateState.availableUpdate?.versionTag
                            it.copy(
                                updateState = it.updateState.copy(
                                    isChecking = false,
                                    availableUpdate = res.update,
                                    downloadedApkPath = if (versionChanged) null else it.updateState.downloadedApkPath,
                                    upToDateChecked = false
                                ),
                                statusMessage = if (manual) "Update available: ${res.update.versionTag}" else it.statusMessage
                            )
                        }
                    }
                    is UpdateCheckResult.UpToDate -> {
                        _ui.update {
                            it.copy(
                                updateState = it.updateState.copy(
                                    isChecking = false,
                                    availableUpdate = null,
                                    downloadedApkPath = null,
                                    upToDateChecked = true
                                ),
                                statusMessage = if (manual) "You're on the latest version (v${currentVersion.removePrefix("v")})" else it.statusMessage
                            )
                        }
                    }
                    is UpdateCheckResult.Error -> {
                        _ui.update {
                            it.copy(
                                updateState = it.updateState.copy(isChecking = false),
                                statusMessage = if (manual) res.message else it.statusMessage
                            )
                        }
                    }
                }
            } finally {
                _ui.update {
                    if (it.updateState.isChecking) {
                        it.copy(updateState = it.updateState.copy(isChecking = false))
                    } else it
                }
                updateCheckBusy.set(false)
            }
        }
    }

    fun downloadAndInstallUpdate(onNeedInstallPermission: (Intent) -> Unit) {
        if (!updateDownloadBusy.compareAndSet(false, true)) return
        val state = _ui.value.updateState
        val update = state.availableUpdate
        if (update == null) {
            updateDownloadBusy.set(false)
            return
        }
        val ctx = getApplication<Application>()
        val cachedPath = state.downloadedApkPath

        viewModelScope.launch(Dispatchers.IO) {
            try {
                if (!cachedPath.isNullOrBlank()) {
                    val cachedFile = File(cachedPath)
                    if (cachedFile.exists() && cachedFile.length() > 0L) {
                        withContext(Dispatchers.Main.immediate) {
                            launchApkInstaller(ctx, cachedFile, onNeedInstallPermission)
                        }
                        return@launch
                    }
                }

                _ui.update { it.copy(updateState = it.updateState.copy(downloadProgress = 0)) }
                val result = AppUpdater.downloadApk(
                    context = ctx,
                    update = update,
                    onProgress = { pct ->
                        _ui.update { it.copy(updateState = it.updateState.copy(downloadProgress = pct)) }
                    }
                )
                result.fold(
                    onSuccess = { apkFile ->
                        _ui.update {
                            it.copy(
                                updateState = it.updateState.copy(
                                    downloadProgress = null,
                                    downloadedApkPath = apkFile.absolutePath
                                )
                            )
                        }
                        withContext(Dispatchers.Main.immediate) {
                            launchApkInstaller(ctx, apkFile, onNeedInstallPermission)
                        }
                    },
                    onFailure = { err ->
                        _ui.update {
                            it.copy(
                                updateState = it.updateState.copy(downloadProgress = null),
                                statusMessage = when (err) {
                                    is SecurityException -> err.message ?: "Couldn't verify the update. Installation blocked."
                                    is IllegalStateException -> err.message ?: "Couldn't download the update. Try again."
                                    else -> "Couldn't download the update. Check your connection and available storage, then try again."
                                }
                            )
                        }
                    }
                )
            } finally {
                _ui.update {
                    if (it.updateState.downloadProgress != null) {
                        it.copy(updateState = it.updateState.copy(downloadProgress = null))
                    } else it
                }
                updateDownloadBusy.set(false)
            }
        }
    }

    private fun launchApkInstaller(
        ctx: Application,
        apkFile: File,
        onNeedInstallPermission: (Intent) -> Unit
    ) {
        when (val res = AppUpdater.installApk(ctx, apkFile)) {
            InstallLaunchResult.Launched -> Unit
            is InstallLaunchResult.NeedsInstallPermission -> {
                showMessage("Allow installing updates from LectureShelf, then return")
                onNeedInstallPermission(res.settingsIntent)
            }
            is InstallLaunchResult.Error -> showMessage(res.message)
        }
    }

    fun showMessage(msg: String) {
        _ui.update { it.copy(statusMessage = msg) }
    }

    fun clearMessage() {
        _ui.update { it.copy(statusMessage = null) }
    }

    private fun detectLanIp(): String = try {
        NetworkInterface.getNetworkInterfaces()?.toList()
            .orEmpty()
            .filter { iface ->
                runCatching { iface.isUp && !iface.isLoopback && !iface.isVirtual }.getOrDefault(false)
            }
            .flatMap { iface ->
                val isWlan = iface.name.startsWith("wlan", ignoreCase = true)
                iface.inetAddresses.toList()
                    .filterIsInstance<Inet4Address>()
                    .filter { !it.isLoopbackAddress && !it.isLinkLocalAddress }
                    .map { addr -> Triple(isWlan, addr.isSiteLocalAddress, addr.hostAddress) }
            }
            .sortedWith(
                compareByDescending<Triple<Boolean, Boolean, String?>> { it.first }
                    .thenByDescending { it.second }
            )
            .firstNotNullOfOrNull { it.third }
            ?: "127.0.0.1"
    } catch (_: Exception) {
        "127.0.0.1"
    }

    companion object {
        const val DEFAULT_TAB_INDEX = 0
        const val ROOT_TAB_COUNT = 2
        const val KEY_SELECTED_TAB = "mist_selected_tab"

        // Former Recorder/Schedule pages both became Today; Library used to be tab 2.
        fun migrateLegacyTab(index: Int?): Int = if (index == 2) 1 else DEFAULT_TAB_INDEX
        private const val MAX_FILENAME_TEMPLATE_LENGTH = 120
        private val SHARE_CODE_REGEX = Regex("^[A-Za-z0-9_-]{4,32}$")

        fun clampTabIndex(index: Int, tabCount: Int = ROOT_TAB_COUNT): Int =
            if (tabCount <= 0) DEFAULT_TAB_INDEX else index.coerceIn(0, tabCount - 1)

        fun completedForLibrary(records: List<RecordingRecord>): List<RecordingRecord> =
            records.filter { it.status == "completed" }

        fun shouldInterceptRootBack(currentTab: Int, overlayOpen: Boolean): Boolean =
            !overlayOpen && clampTabIndex(currentTab) != DEFAULT_TAB_INDEX

        fun shouldClearActivePlayback(
            activePlaybackId: String?,
            resolvedRecordingPresent: Boolean,
            recordingsLoaded: Boolean
        ): Boolean = activePlaybackId != null && !resolvedRecordingPresent && recordingsLoaded
    }
}
