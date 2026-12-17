package com.ryno.classrecorder.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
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
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URI
import java.security.SecureRandom
import java.util.Base64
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
    val mcpStatus: McpStatus = McpStatus(false, AppDefaults.MCP_PORT, emptyList()),
    val mcpAuthToken: String = "",
    val mcpAllowLan: Boolean = false,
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

class MainViewModel(application: Application) : AndroidViewModel(application) {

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

    val recorderState = RecordingService.state

    private val lastSeenDataVersion = AtomicLong(-1L)
    private val exportBusy = AtomicBoolean(false)
    private val updateCheckBusy = AtomicBoolean(false)
    private val updateDownloadBusy = AtomicBoolean(false)
    private val mcpToggleBusy = AtomicBoolean(false)

    @Volatile
    private var pendingExportTarget: ExportTarget = ExportTarget.All
    @Volatile
    private var pendingExportFormat: ExportFormat = ExportFormat.ZIP

    private val mcpPreferences by lazy {
        getApplication<Application>().getSharedPreferences("mcp_preferences", Context.MODE_PRIVATE)
    }

    private val schedulePreferences by lazy {
        getApplication<Application>().getSharedPreferences("schedule_preferences", Context.MODE_PRIVATE)
    }

    init {
        val ctx = getApplication<Application>()
        AppRecordingBridge.ensureCoreInitialized(ctx)

        if (PromotionGrant.isShizukuReady() && PromotionGrant.hasPermission(ctx)) {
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
            val token = loadOrCreateMcpToken()
            val allowLan = mcpPreferences.getBoolean(PREF_MCP_ALLOW_LAN, false)
            _ui.update { it.copy(mcpAuthToken = token, mcpAllowLan = allowLan) }

            val activeId = RecordingService.state.value.activeRecording?.id
            val recovered = RecordingFailsafe.recoverOrphanedRecordings(ctx, activeId)
            if (recovered > 0) {
                val suffix = if (recovered == 1) "recording" else "recordings"
                _ui.update { it.copy(statusMessage = "Recovered $recovered interrupted $suffix") }
            }
            refreshAll()
        }
        checkForUpdates(manual = false)
    }

    private fun parseCoreJson(raw: String): JSONObject? = runCatching { JSONObject(raw) }.getOrNull()

    private fun generateMcpToken(): String {
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    private fun loadOrCreateMcpToken(): String {
        val existing = mcpPreferences.getString(PREF_MCP_AUTH_TOKEN, null)?.trim()
        if (!existing.isNullOrEmpty()) return existing
        val generated = generateMcpToken()
        mcpPreferences.edit().putString(PREF_MCP_AUTH_TOKEN, generated).apply()
        return generated
    }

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
                    mcpStatus = mcp,
                    lanIp = ip,
                    filenameTemplate = savedTmpl.ifBlank { prev.filenameTemplate.ifBlank { AppDefaults.FILENAME_TEMPLATE } },
                    dateFormat = savedFmt.ifBlank { prev.dateFormat.ifBlank { AppDefaults.DATE_FORMAT } },
                    scheduleSourceInput = sched?.sourceUrl ?: prev.scheduleSourceInput
                )
            }
        }
    }

    /**
     * Lightweight foreground-only tick invoked while the Activity is STARTED.
     * Skips SQLite recordings/schedule reads unless Rust's atomic `dataVersion` changed,
     * and avoids emitting duplicate states when nothing changed.
     */
    suspend fun refreshForegroundTick() = withContext(Dispatchers.IO) {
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
                recordings = recs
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
        updateSchedule("Schedule synced", trimmed) { RustCore.syncSchedule(trimmed) }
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
        updateSchedule("Schedule synced", sourceUrl, signedIn = true) {
            RustCore.importScheduleJson(json, sourceUrl)
        }
    }

    fun importSchedule(uri: Uri) {
        updateSchedule("Schedule imported") {
            val stream = getApplication<Application>().contentResolver.openInputStream(uri)
                ?: throw IOException("Could not open the timetable file")
            val json = stream.bufferedReader().use { reader ->
                val content = StringBuilder()
                val buffer = CharArray(8192)
                while (true) {
                    val count = reader.read(buffer)
                    if (count == -1) break
                    if (content.length + count > 1_048_576) {
                        throw IOException("The timetable JSON is too large")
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
                refreshAll()
                _ui.update { it.copy(isSyncing = false, statusMessage = successMessage) }
            } else {
                val message = response?.optString("error")?.takeIf { it.isNotBlank() }
                    ?: result.exceptionOrNull()?.message ?: "Could not update the timetable"
                _ui.update {
                    it.copy(isSyncing = false, statusMessage = message)
                }
            }
        }
    }

    fun selectCourseOverride(course: CourseSlot?) {
        _ui.update { it.copy(selectedCourseOverride = course) }
    }

    fun startRecording() {
        val app = getApplication<Application>()
        if (!AndroidAudioInputMonitor.hasRecordAudioPermission(app)) {
            showMessage("Microphone permission required before recording")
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
        if (recorderState.value.isRecording) {
            showMessage("Stop the active recording first")
            return
        }
        val app = getApplication<Application>()
        if (!AndroidAudioInputMonitor.hasRecordAudioPermission(app)) {
            showMessage("Microphone permission required before recording")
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

    fun updateNotes(id: String, notes: String, tags: List<String>) {
        viewModelScope.launch(Dispatchers.IO) {
            val res = parseCoreJson(RustCore.updateRecordingNotes(id, notes, JSONArray(tags).toString()))
            if (res?.optBoolean("ok") != true) {
                val msg = res?.optString("error")?.ifBlank { null } ?: "Failed to update notes"
                _ui.update { it.copy(statusMessage = msg) }
            }
            refreshAll()
        }
    }

    fun prepareExport(target: ExportTarget, format: ExportFormat = ExportFormat.ZIP) {
        pendingExportTarget = target
        pendingExportFormat = format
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
                completed = true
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
        val target = pendingExportTarget
        val format = pendingExportFormat
        viewModelScope.launch(Dispatchers.IO) {
            var completed = false
            try {
                val allRecordings = _ui.value.recordings.ifEmpty {
                    val recObj = parseCoreJson(RustCore.listRecordings(""))
                    if (recObj?.optBoolean("ok") == true) {
                        JsonModels.parseRecordings(recObj.optJSONArray("data"))
                    } else emptyList()
                }
                val recordings = when (target) {
                    ExportTarget.All -> allRecordings
                    is ExportTarget.Course -> allRecordings.filter {
                        it.courseName.ifBlank { "Uncategorized" } == target.courseName
                    }
                    is ExportTarget.Selected -> allRecordings.filter { target.ids.contains(it.id) }
                }
                _ui.update { it.copy(exportProgress = ExportProgress(0, recordings.size)) }
                val result = if (format == ExportFormat.SINGLE_AUDIO && recordings.size == 1) {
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
                completed = true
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
                    "Exported ${result.exportedCount} $unit to ZIP (${result.missingCount} missing on disk)"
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
                val msg = res?.optString("error")?.ifBlank { null } ?: "Failed to delete recording"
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
                    "Failed to delete $failedCount of ${uniqueIds.size} recordings"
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
        if (orderedRecords.size < 2 || _ui.value.isCombining) return
        _ui.update { it.copy(isCombining = true, statusMessage = null) }
        viewModelScope.launch(Dispatchers.IO) {
            val ctx = getApplication<Application>()
            var preparedId: String? = null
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

                val prepObj = parseCoreJson(RustCore.prepareRecording(overrideJson))
                if (prepObj?.optBoolean("ok", false) != true) {
                    throw IOException(
                        prepObj?.optString("error")?.ifBlank { null } ?: "Failed to prepare combined recording"
                    )
                }
                val destRec = JsonModels.parseRecording(prepObj.getJSONObject("data"))
                preparedId = destRec.id

                val mergedDurationMs = RecordingMerger.mergeM4aFiles(
                    inputs = orderedRecords.map { File(it.filePath) },
                    outputFile = File(destRec.filePath)
                )

                RecordingFailsafe.completeWithRetry(ctx, destRec.id, mergedDurationMs)

                val mergedNotes = RecordingMerger.mergeNotes(orderedRecords)
                val mergedTags = RecordingMerger.mergeTags(orderedRecords)
                if (mergedNotes.isNotBlank() || mergedTags.isNotEmpty()) {
                    RustCore.updateRecordingNotes(destRec.id, mergedNotes, JSONArray(mergedTags).toString())
                }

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
                    "Combined ${orderedRecords.size} recordings (failed to delete $failedDeletes originals)"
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
                        statusMessage = e.message ?: "Failed to combine recordings"
                    )
                }
            }
        }
    }

    fun setMcpAllowLan(allow: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            mcpPreferences.edit().putBoolean(PREF_MCP_ALLOW_LAN, allow).apply()
            _ui.update { it.copy(mcpAllowLan = allow) }
            if (_ui.value.mcpStatus.running) {
                restartMcpServerLocked(
                    port = _ui.value.mcpStatus.port,
                    token = _ui.value.mcpAuthToken.ifBlank { loadOrCreateMcpToken() },
                    allowLan = allow
                )
            }
        }
    }

    fun rotateMcpToken() {
        viewModelScope.launch(Dispatchers.IO) {
            val newToken = generateMcpToken()
            mcpPreferences.edit().putString(PREF_MCP_AUTH_TOKEN, newToken).apply()
            _ui.update {
                it.copy(
                    mcpAuthToken = newToken,
                    statusMessage = "MCP token rotated"
                )
            }
            if (_ui.value.mcpStatus.running) {
                restartMcpServerLocked(
                    port = _ui.value.mcpStatus.port,
                    token = newToken,
                    allowLan = _ui.value.mcpAllowLan
                )
            }
        }
    }

    private suspend fun restartMcpServerLocked(port: Int, token: String, allowLan: Boolean) {
        if (!mcpToggleBusy.compareAndSet(false, true)) return
        try {
            RustCore.stopMcpServer()
            val res = parseCoreJson(RustCore.startMcpServer(port, token, allowLan))
            if (res?.optBoolean("ok") != true) {
                _ui.update {
                    it.copy(statusMessage = res?.optString("error")?.ifBlank { null } ?: "MCP failed")
                }
            }
            val ip = detectLanIp()
            _ui.update { it.copy(lanIp = ip) }
            refreshForegroundTick()
        } finally {
            mcpToggleBusy.set(false)
        }
    }

    fun toggleMcpServer(port: Int = AppDefaults.MCP_PORT, authToken: String = "") {
        if (!mcpToggleBusy.compareAndSet(false, true)) return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                if (_ui.value.mcpStatus.running) {
                    val res = parseCoreJson(RustCore.stopMcpServer())
                    if (res?.optBoolean("ok") == false) {
                        _ui.update {
                            it.copy(statusMessage = res.optString("error").ifBlank { "Failed to stop MCP" })
                        }
                    }
                } else {
                    val effectiveToken = authToken.trim().ifBlank {
                        _ui.value.mcpAuthToken.ifBlank { loadOrCreateMcpToken() }
                    }
                    val allowLan = _ui.value.mcpAllowLan
                    if (authToken.isBlank() && _ui.value.mcpAuthToken != effectiveToken) {
                        _ui.update { it.copy(mcpAuthToken = effectiveToken) }
                    }
                    val res = parseCoreJson(RustCore.startMcpServer(port, effectiveToken, allowLan))
                    if (res?.optBoolean("ok") != true) {
                        _ui.update {
                            it.copy(statusMessage = res?.optString("error")?.ifBlank { null } ?: "MCP failed")
                        }
                    }
                }
                val ip = detectLanIp()
                _ui.update { it.copy(lanIp = ip) }
                refreshForegroundTick()
            } finally {
                mcpToggleBusy.set(false)
            }
        }
    }

    fun saveFilenameTemplate(template: String, dateFormat: String) {
        val cappedTemplate = template.trim().take(MAX_FILENAME_TEMPLATE_LENGTH)
        val cleanDateFormat = dateFormat.trim()
        viewModelScope.launch(Dispatchers.IO) {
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
                    ?: "Failed to save filename format"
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
                                statusMessage = if (manual) "Update check failed: ${res.message}" else it.statusMessage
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
                                statusMessage = "Download failed: ${err.message ?: "network error"}"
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
        private const val PREF_MCP_AUTH_TOKEN = "auth_token"
        private const val PREF_MCP_ALLOW_LAN = "allow_lan"
        private const val MAX_FILENAME_TEMPLATE_LENGTH = 120
        private val SHARE_CODE_REGEX = Regex("^[A-Za-z0-9_-]{4,32}$")
    }
}
