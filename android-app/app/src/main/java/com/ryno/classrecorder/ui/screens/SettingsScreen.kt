package com.ryno.classrecorder.ui.screens

import androidx.compose.runtime.key
import androidx.compose.ui.graphics.graphicsLayer
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import com.ryno.classrecorder.ui.components.DshBackdrop
import com.ryno.classrecorder.ui.components.inactivePage
import com.ryno.classrecorder.ui.theme.SettingsAxis
import com.ryno.classrecorder.ui.theme.rememberSettingsAxis
import com.ryno.classrecorder.ui.theme.tabAxisOffset
import kotlinx.coroutines.CancellationException
import androidx.compose.ui.unit.Dp
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ryno.classrecorder.core.AppDefaults
import com.ryno.classrecorder.core.PortalScheduleEndpoint
import com.ryno.classrecorder.core.audio.ActiveMicState
import com.ryno.classrecorder.core.audio.AudioInputDevice
import com.ryno.classrecorder.ui.AppearancePreferences
import com.ryno.classrecorder.ui.CustomBackground
import com.ryno.classrecorder.ui.CustomBackgroundRevision
import com.ryno.classrecorder.ui.DshThemeMode
import com.ryno.classrecorder.ui.MainUiState
import com.ryno.classrecorder.ui.components.AppPage
import com.ryno.classrecorder.ui.components.DshConfirmSheet
import com.ryno.classrecorder.ui.components.DshIcons
import com.ryno.classrecorder.ui.components.DshPrimaryButton
import com.ryno.classrecorder.ui.components.DshSecondaryButton
import com.ryno.classrecorder.ui.components.DshTextField
import com.ryno.classrecorder.ui.components.ListCardDivider
import com.ryno.classrecorder.ui.components.ListPageCard
import com.ryno.classrecorder.ui.components.ListPageRow
import com.ryno.classrecorder.ui.components.SettingsIcon
import com.ryno.classrecorder.ui.components.SettingsSwitchTile
import com.ryno.classrecorder.ui.components.StatusDot
import com.ryno.classrecorder.ui.theme.AppAccent
import com.ryno.classrecorder.ui.theme.AppSpace
import com.ryno.classrecorder.ui.theme.ClassRecorderTheme
import com.ryno.classrecorder.ui.theme.StatusTone
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val MAX_TEMPLATE_LENGTH = 120
private const val MAX_SCHEDULE_ADDRESS = 4096

private enum class SettingsPage(val title: String) {
    Home("Settings"), Timetable("Timetable"), Names("File names"), Look("Appearance"),
    Assistants("AI assistants"), Updates("App updates")
}

/**
 * Native Settings hub; each group keeps real application actions and preferences.
 */
@Composable
internal fun SettingsScreen(
    ui: MainUiState,
    active: Boolean,
    isStillActive: () -> Boolean,
    outerAxis: SettingsAxis,
    isRecording: Boolean = false,
    hasMicPermission: Boolean = true,
    onDismiss: () -> Unit,
    onRequestMicPermission: () -> Unit = {},
    onRequestBluetoothPermission: () -> Unit = {},
    onSelectAutoMicrophone: () -> Unit = {},
    onSelectMicrophone: (AudioInputDevice) -> Unit = {},
    onRefreshAudioInputs: () -> Unit = {},
    onSelectThemeMode: (DshThemeMode) -> Unit,
    onSelectAccentId: (String) -> Unit,
    onSaveFilenameTemplate: (String, String) -> Unit,
    onSyncSchedule: (String) -> Unit,
    onToggleMcp: () -> Unit,
    onCheckUpdates: () -> Unit = {},
    onInstallUpdate: ((Intent) -> Unit) -> Unit = {},
    onShowMessage: (String) -> Unit,
    onOpenPortalSignIn: (PortalScheduleEndpoint) -> Unit = {},
    bottomContentInset: Dp = 0.dp,
    onImportSchedule: (() -> Unit)? = null,
    onClearTimetable: () -> Unit = {},
    onImportScreenshot: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var page by rememberSaveable { mutableStateOf(SettingsPage.Home) }
    var drawnChild by remember { mutableStateOf(page.takeUnless { it == SettingsPage.Home }) }
    val reduced = ClassRecorderTheme.reducedMotion
    val reducedNow by rememberUpdatedState(reduced)
    val checkActive by rememberUpdatedState(isStillActive)
    fun activeNow() = checkActive()
    val childAxis = rememberSettingsAxis(drawnChild != null && drawnChild == page, reduced)
    val childClosed by remember { derivedStateOf { childAxis.position == 0f } }
    val childFullyOpen by remember { derivedStateOf { childAxis.position == 1f } }
    val readingDirection = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
    val pageStates = rememberSaveableStateHolder()
    val focus = LocalFocusManager.current
    var lastPage by remember { mutableStateOf(page) }
    LaunchedEffect(page, active) {
        if (!active || page != lastPage) focus.clearFocus(force = true)
        lastPage = page
    }
    // A different subpage selected during a pop waits for the current child to
    // finish leaving; reselecting the same child reverses its existing axis.
    LaunchedEffect(page, childClosed) {
        if (childClosed) drawnChild = page.takeUnless { it == SettingsPage.Home }
    }
    fun push(to: SettingsPage) {
        if (!activeNow() || page != SettingsPage.Home) return
        if (childClosed || reducedNow) drawnChild = to
        page = to
    }
    fun navigateBack() {
        if (!activeNow()) return
        if (page == SettingsPage.Home) {
            outerAxis.settle(false, reducedNow)
            onDismiss()
        } else {
            page = SettingsPage.Home
            childAxis.settle(false, reducedNow)
        }
    }
    var showMcpEndpoints by rememberSaveable { mutableStateOf(false) }
    var showMicPicker by rememberSaveable { mutableStateOf(false) }
    var showClearTimetable by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(active, page) {
        if (!active || page != SettingsPage.Home) showMicPicker = false
        if (!active || page != SettingsPage.Timetable) showClearTimetable = false
    }
    // A single handler owns the whole settings stack; visible departing pages do
    // not register their own handlers. Commit continues from the finger's progress.
    if (active) PredictiveBackHandler(enabled = !showMicPicker && !showClearTimetable) { events ->
        val startingPage = page
        val axis = if (startingPage == SettingsPage.Home) outerAxis else childAxis
        val from = axis.beginBack()
        try {
            events.collect { event -> axis.followBack(from, event.progress, reducedNow) }
            if (activeNow() && page == startingPage) navigateBack()
            else axis.settle(activeNow() && (axis === outerAxis || page != SettingsPage.Home), reducedNow)
        } catch (cancel: CancellationException) {
            axis.settle(activeNow() && (axis === outerAxis || page != SettingsPage.Home), reducedNow)
            throw cancel
        }
    }
    var scheduleUrl by rememberSaveable(ui.scheduleSourceInput) { mutableStateOf(ui.scheduleSourceInput.take(MAX_SCHEDULE_ADDRESS)) }
    var templateInput by rememberSaveable(ui.filenameTemplate) {
        mutableStateOf(ui.filenameTemplate.take(MAX_TEMPLATE_LENGTH))
    }
    var dateFormatInput by rememberSaveable(ui.dateFormat) { mutableStateOf(RecordingNames.dateFormat(ui.dateFormat)) }
    val returnToPreset = { onSelectAccentId(AppearancePreferences.loadLastPresetId(context)) }
    val activeMcpUrl = "http://${ui.lanIp}:${ui.mcpStatus.port}/mcp"
    val sampleCourse = ui.schedule?.slots?.asSequence()
        ?.flatMap { it.days.asSequence() }
        ?.firstOrNull { it != null && it.name.isNotBlank() }

    // -- Custom background ------------------------------------------------
    val revision = CustomBackgroundRevision.value
    val customBackgroundPath = remember(revision) { AppearancePreferences.loadBackgroundPath(context) }
    // Live slider value, committed to prefs on release (see onValueChangeFinished).
    var blurStrength by remember {
        mutableFloatStateOf(AppearancePreferences.loadBackgroundBlur(context))
    }
    var importing by remember { mutableStateOf(false) }
    val pickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null || importing || !activeNow() || page != SettingsPage.Look) return@rememberLauncherForActivityResult
        importing = true
        val appContext = context.applicationContext
        scope.launch {
            // Back/rotation cannot abandon publication after the atomic file replacement.
            withContext(NonCancellable) {
                try {
                    val saved = withContext(Dispatchers.IO) { CustomBackground.save(appContext, uri) }
                    if (saved != null) {
                        onSelectAccentId(AppearancePreferences.PHOTO_ACCENT_ID)
                        CustomBackgroundRevision.bump()
                    } else onShowMessage("Couldn't load this photo")
                } finally { importing = false }
            }
        }
    }

    val installPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (activeNow() && page == SettingsPage.Updates && context.packageManager.canRequestPackageInstalls()) {
            onInstallUpdate { }
        }
    }

    val sampleValues = remember(sampleCourse) {
        mapOf(
            "class" to (sampleCourse?.name ?: "Intro to Algorithms"),
            "room" to (sampleCourse?.room?.ifBlank { "Room 204" } ?: "Room 204"),
            "teacher" to (sampleCourse?.teacher?.ifBlank { "Teacher" } ?: "Teacher"),
            "time" to "1015", "lesson number" to "1", "slot" to "3"
        )
    }
    val livePreviewName = remember(templateInput, dateFormatInput, sampleValues) {
        UiFormatters.previewFilename(
            template = templateInput,
            dateFormat = dateFormatInput,
            courseName = sampleValues.getValue("class"),
            room = sampleValues.getValue("room"),
            teacher = sampleValues.getValue("teacher"),
            slot = sampleValues.getValue("slot"),
            timeText = sampleValues.getValue("time")
        )
    }

    val submitScheduleSync = {
        val trimmed = scheduleUrl.trim()
        if (trimmed.isNotEmpty() && !ui.isSyncing) {
            val endpoint = PortalScheduleEndpoint.parse(trimmed)
            if (endpoint != null) {
                onOpenPortalSignIn(endpoint)
            } else {
                onSyncSchedule(trimmed)
            }
        }
    }

    // One Settings backdrop and one owner of editable state/launchers. Each keyed
    // page is visible only while needed, and only the destination owns input.
    DshBackdrop(Modifier.fillMaxSize().clipToBounds()) {
        val child = drawnChild
        val homeShown = page == SettingsPage.Home || !childFullyOpen || page != child
        val childShown = child != null && (page == child || (!childClosed && !reduced))
        for (visualPage in listOfNotNull(SettingsPage.Home.takeIf { homeShown }, child.takeIf { childShown })) key(visualPage) {
            val interactive = active && page == visualPage
            fun canAct() = activeNow() && page == visualPage
            val index = if (visualPage == SettingsPage.Home) 0 else 1
            pageStates.SaveableStateProvider(visualPage.name) {
                AppPage(
                    modifier = Modifier.graphicsLayer {
                        val position = if (reduced) (if (page == SettingsPage.Home) 0f else 1f) else childAxis.position
                        translationX = tabAxisOffset(index, position, size.width, readingDirection)
                    }.then(if (interactive) Modifier else Modifier.inactivePage()),
                    handleBackGesture = false,
                    sharedBackdrop = true,
                    title = visualPage.title,
                    onBack = { if (canAct()) navigateBack() }
                ) {
                    item(key = "settings_body") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            if (visualPage == SettingsPage.Home) {
                                val school = ui.schedule?.schoolName?.takeIf { it.isNotBlank() }
                                val activeColor = when (ui.accentId) {
                                    AppearancePreferences.PHOTO_ACCENT_ID -> "photo color"
                                    AppAccent.WALLPAPER_ID -> "wallpaper color"
                                    else -> AppAccent.preset(ui.accentId).label
                                }
                                ListPageCard(contentPadding = PaddingValues(0.dp)) {
                                    ListPageRow(title = "Timetable", subtitle = school ?: "Not added yet", leading = { MistSettingsGlyph(DshIcons.CalendarMonth) },
                                        subtitleMaxLines = 1, onClick = { if (canAct()) push(SettingsPage.Timetable) })
                                    ListCardDivider(startIndent = 70.dp)
                                    ListPageRow(title = "File names", subtitle = livePreviewName, leading = { MistSettingsGlyph(DshIcons.File) },
                                        subtitleMaxLines = 1, onClick = { if (canAct()) push(SettingsPage.Names) })
                                }
                                ListPageCard(contentPadding = PaddingValues(0.dp)) {
                                    ListPageRow(title = "Appearance", subtitle = "${ui.themeMode.name.lowercase().replaceFirstChar { it.titlecase() }}, $activeColor",
                                        leading = { MistSettingsGlyph(DshIcons.Palette) }, onClick = { if (canAct()) push(SettingsPage.Look) })
                                }
                                ListPageCard(contentPadding = PaddingValues(0.dp)) {
                                    ListPageRow(title = "AI assistants", subtitle = if (ui.mcpStatus.running) "On for this Wi-Fi network" else "Off",
                                        leading = { MistSettingsGlyph(DshIcons.AutoAwesome) }, onClick = { if (canAct()) push(SettingsPage.Assistants) })
                                }
                                ListPageCard(contentPadding = PaddingValues(0.dp)) {
                                    ListPageRow(title = "App updates", subtitle = "Version ${ui.updateState.currentVersion.removePrefix("v")}",
                                        leading = { MistSettingsGlyph(DshIcons.Update) }, onClick = { if (canAct()) push(SettingsPage.Updates) },
                                        trailing = {
                                            DshSecondaryButton(label = if (ui.updateState.isChecking) "Checking…" else "Check",
                                                enabled = !ui.updateState.isChecking,
                                                onClick = {
                                                    if (canAct()) {
                                                        onCheckUpdates()
                                                        push(SettingsPage.Updates)
                                                    }
                                                }, minHeight = 48.dp, labelMaxLines = 2)
                                        }, showChevron = false)
                                }
                            }
                            if (visualPage == SettingsPage.Assistants) {
                                ListPageCard(contentPadding = PaddingValues(0.dp)) {
                                    SettingsSwitchTile(
                                        title = "Allow AI assistants",
                                        subtitle = "When enabled, apps on this Wi-Fi can read your timetable and recordings, read and write notes, and control recording.",
                                        checked = ui.mcpStatus.running,
                                        onCheckedChange = { if (canAct() && it != ui.mcpStatus.running) onToggleMcp() }
                                    )
                                }
                                if (ui.mcpStatus.running) {
                                    ListPageCard(title = "Connection address", contentPadding = PaddingValues(18.dp)) {
                                        MistSettingsCodeWell(activeMcpUrl)
                                        Spacer(Modifier.height(12.dp))
                                        DshPrimaryButton(label = "Copy address", icon = DshIcons.ContentCopy,
                                            modifier = Modifier.fillMaxWidth(), minHeight = 52.dp, onClick = {
                                                if (canAct()) {
                                                    UiFormatters.copyToClipboard(context, "Connection address", activeMcpUrl)
                                                    onShowMessage("Copied connection URL")
                                                }
                                            })
                                    }
                                    ListPageCard(contentPadding = PaddingValues(0.dp)) {
                                        ListPageRow(title = "Connect over USB instead", onClick = { if (canAct()) showMcpEndpoints = !showMcpEndpoints },
                                            trailing = { Icon(if (showMcpEndpoints) DshIcons.ExpandLess else DshIcons.ChevronRight, null) })
                                        if (showMcpEndpoints) {
                                            val command = "adb forward tcp:${ui.mcpStatus.port} tcp:${ui.mcpStatus.port}"
                                            Column(Modifier.padding(start = 18.dp, end = 18.dp, bottom = 18.dp),
                                                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                                MistSettingsCodeWell(command)
                                                DshSecondaryButton(label = "Copy command", icon = DshIcons.ContentCopy, modifier = Modifier.fillMaxWidth(),
                                                    onClick = {
                                                        if (canAct()) {
                                                            UiFormatters.copyToClipboard(context, "USB forwarding command", command)
                                                            onShowMessage("Copied ADB command")
                                                        }
                                                    })
                                            }
                                        }
                                    }
                                    if (ui.mcpStatus.recentCalls.isNotEmpty()) {
                                        ListPageCard(title = "Recent activity", contentPadding = PaddingValues(0.dp)) {
                                            ui.mcpStatus.recentCalls.takeLast(5).asReversed().forEachIndexed { index, call ->
                                                if (index > 0) ListCardDivider()
                                                ListPageRow(title = call, titleStyle = MaterialTheme.typography.bodyLarge,
                                                    showChevron = false)
                                            }
                                        }
                                    }
                                }
                            }
                            if (visualPage == SettingsPage.Home) {
                                // 1b. Recording / Microphone Section
                                val mic = ui.micState
                                val isMicFallback = mic.activeState is ActiveMicState.FallbackToDefault
                                val preferredActive = mic.activeState as? ActiveMicState.PreferredActive
                                val micSubtitle = when {
                                    !hasMicPermission -> "Microphone access needed"
                                    mic.activeState is ActiveMicState.FallbackToDefault -> {
                                        val fb = mic.activeState
                                        "${fb.savedName} unavailable · Using ${fb.activeLabel}"
                                    }
                                    preferredActive != null -> {
                                        val dev = preferredActive.device
                                        "${dev.displayName} · ${dev.detailLabel}"
                                    }
                                    mic.activeState is ActiveMicState.SystemDefault -> {
                                        val predicted = mic.activeState.predictedDevice?.displayName
                                        if (!predicted.isNullOrBlank()) "Default · $predicted" else "Automatic"
                                    }
                                    else -> "Automatic"
                                }
                                val micIcon = when {
                                    !hasMicPermission || isMicFallback -> DshIcons.MicOff
                                    preferredActive != null -> iconForMicCategory(preferredActive.device.category)
                                    else -> DshIcons.Mic
                                }

                                ListPageCard(
                                    title = "Recording",
                                    footer = if (isRecording) {
                                        "Recording in progress. Changes apply to the next recording."
                                    } else {
                                        "Uses the default mic if your chosen mic disconnects."
                                    }
                                ) {
                                    ListPageRow(
                                        title = "Microphone",
                                        subtitle = micSubtitle,
                                        leading = { MistSettingsGlyph(micIcon, when {
                                            !hasMicPermission -> MaterialTheme.colorScheme.error
                                            isMicFallback -> ClassRecorderTheme.dshColors.warning
                                            else -> null
                                        }) },
                                        iconTint = when {
                                            !hasMicPermission -> MaterialTheme.colorScheme.error
                                            isMicFallback -> ClassRecorderTheme.dshColors.warning
                                            else -> null
                                        },
                                        trailing = when {
                                            !hasMicPermission -> ({ StatusDot(tone = StatusTone.Error, size = 7.dp) })
                                            isMicFallback -> ({ StatusDot(tone = StatusTone.Warn, size = 7.dp) })
                                            else -> null
                                        },
                                        showChevron = true,
                                        onClick = {
                                            if (!canAct()) return@ListPageRow
                                            if (hasMicPermission) {
                                                showMicPicker = true
                                            } else {
                                                onRequestMicPermission()
                                            }
                                        }
                                    )
                                }

                            }
                            if (visualPage == SettingsPage.Look) {
                                AppearanceEditor(
                                    themeMode = ui.themeMode, accentId = ui.accentId,
                                    photoPath = customBackgroundPath, importing = importing, blur = blurStrength,
                                    onMode = { if (canAct()) onSelectThemeMode(it) }, onAccent = { if (canAct()) onSelectAccentId(it) },
                                    onRestorePreset = { if (canAct()) returnToPreset() },
                                    onBlur = { if (canAct()) blurStrength = it },
                                    onBlurFinished = {
                                        if (canAct()) {
                                            AppearancePreferences.saveBackgroundBlur(context, blurStrength)
                                            CustomBackgroundRevision.bump()
                                        }
                                    },
                                    onPick = { if (canAct()) pickerLauncher.launch(arrayOf("image/*")) },
                                    onClear = {
                                        if (canAct() && customBackgroundPath != null && !importing) {
                                            importing = true
                                            scope.launch {
                                                withContext(NonCancellable) {
                                                    try {
                                                        withContext(Dispatchers.IO) { CustomBackground.clear(context.applicationContext) }
                                                        onSelectAccentId(AppearancePreferences.load(context).second)
                                                        CustomBackgroundRevision.bump()
                                                    } finally { importing = false }
                                                }
                                            }
                                        }
                                    }
                                )
                            }
                            if (visualPage == SettingsPage.Timetable) {
                                // 3. Class Schedule Section
                                if (ui.schedule != null) ListPageCard(contentPadding = PaddingValues(18.dp)) {
                                    Text(ui.schedule.schoolName.ifBlank { "My timetable" },
                                        style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
                                    Text("${ui.schedule.slots.size} ${if (ui.schedule.slots.size == 1) "period" else "periods"}", style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                } else Text("Add your timetable to fill in classes, rooms and teachers.",
                                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                ListPageCard(title = if (ui.schedule != null) "Use a different timetable" else null,
                                    contentPadding = PaddingValues(vertical = 8.dp)) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 10.dp),
                                        verticalArrangement = Arrangement.spacedBy(12.dp)
                                    ) {
                                        DshTextField(
                                            value = scheduleUrl,
                                            onValueChange = { if (canAct()) {
                                                if (it.length <= MAX_SCHEDULE_ADDRESS) scheduleUrl = it
                                                else onShowMessage("Link is too long (max $MAX_SCHEDULE_ADDRESS characters)")
                                            } },
                                            label = "Portal address or share link",
                                            placeholder = "portal.example.com",
                                            mono = true,
                                            imeAction = ImeAction.Go,
                                            onImeAction = { if (canAct()) submitScheduleSync() }
                                        )
                                        Text("Syncing or importing replaces all existing classes. Recordings and notes are kept.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = ClassRecorderTheme.dshColors.textTertiary)
                                        DshPrimaryButton(
                                            label = if (ui.isSyncing) "Syncing…" else "Sync timetable",
                                            minHeight = 52.dp,
                                            enabled = scheduleUrl.isNotBlank() && !ui.isSyncing,
                                            onClick = { if (canAct()) submitScheduleSync() },
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }
                                }
                                if (onImportSchedule != null || onImportScreenshot != null) {
                                    ListPageCard(title = "Other import methods") {
                                        val importModifier = Modifier.alpha(if (ui.isSyncing) .45f else 1f)
                                        if (onImportSchedule != null) ListPageRow(
                                            title = "Timetable file",
                                            leading = { MistSettingsGlyph(DshIcons.File) },
                                            modifier = importModifier,
                                            onClick = if (ui.isSyncing) null else ({ if (canAct()) onImportSchedule() })
                                        )
                                        if (onImportSchedule != null && onImportScreenshot != null) ListCardDivider(startIndent = 70.dp)
                                        if (onImportScreenshot != null) ListPageRow(
                                            title = "UniGent screenshot",
                                            leading = { MistSettingsGlyph(DshIcons.Image) },
                                            modifier = importModifier,
                                            onClick = if (ui.isSyncing) null else ({ if (canAct()) onImportScreenshot() })
                                        )
                                    }
                                }
                                if (ui.schedule != null) DshSecondaryButton(
                                    label = "Clear timetable", icon = DshIcons.Trash, danger = true,
                                    enabled = !ui.isSyncing && !isRecording,
                                    onClick = { if (canAct()) showClearTimetable = true },
                                    modifier = Modifier.fillMaxWidth(), minHeight = 52.dp, labelMaxLines = 2
                                )

                            }
                            if (visualPage == SettingsPage.Names) {
                                FilenameEditor(
                                    template = templateInput, dateFormat = dateFormatInput, preview = livePreviewName, sampleValues = sampleValues,
                                    onTemplate = { if (canAct()) { if (it.length <= MAX_TEMPLATE_LENGTH) templateInput = it else onShowMessage("Use at most $MAX_TEMPLATE_LENGTH characters") } },
                                    onDateFormat = { if (canAct()) dateFormatInput = it },
                                    onReset = {
                                        if (canAct()) {
                                            templateInput = AppDefaults.FILENAME_TEMPLATE
                                            dateFormatInput = AppDefaults.DATE_FORMAT
                                            onSaveFilenameTemplate(templateInput, dateFormatInput)
                                        }
                                    },
                                    onSave = { if (canAct()) onSaveFilenameTemplate(templateInput.trim(), dateFormatInput) }
                                )
                            }
                            if (visualPage == SettingsPage.Updates) {
                                // 5. App updates
                                val upd = ui.updateState
                                val available = upd.availableUpdate
                                val dlProgress = upd.downloadProgress
                                val updateSubtitle = when {
                                    dlProgress != null -> "Downloading ${available?.versionTag.orEmpty()}… $dlProgress%"
                                    available != null -> buildString {
                                        append("Update ${available.versionTag} available")
                                        if (available.apkSizeBytes > 0L) {
                                            append(" · ")
                                            append(UiFormatters.formatFileSize(available.apkSizeBytes))
                                        }
                                    }
                                    upd.isChecking -> "Checking for updates…"
                                    upd.upToDateChecked -> "Up to date"
                                    else -> "Check for updates"
                                }

                                ListPageCard(
                                    title = "App updates",
                                    footer = "Downloads signed updates from the official GitHub release."
                                ) {
                                    ListPageRow(
                                        title = "LectureShelf v${upd.currentVersion.removePrefix("v")}",
                                        subtitle = updateSubtitle,
                                        leading = {
                                            SettingsIcon(
                                                icon = if (available != null) DshIcons.AutoAwesome else DshIcons.Refresh,
                                                tintSlot = if (available != null) 0 else 2
                                            )
                                        }
                                    )
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(start = 16.dp, top = 4.dp, end = 16.dp, bottom = 14.dp),
                                        verticalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        if (available != null && available.releaseNotes.isNotBlank()) {
                                            Text(
                                                text = available.releaseNotes
                                                    .lineSequence()
                                                    .map { it.trim().removePrefix("#").removePrefix("##").removePrefix("###").trim() }
                                                    .filter { it.isNotBlank() }
                                                    .take(4)
                                                    .joinToString("\n"),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = ClassRecorderTheme.dshColors.textTertiary,
                                                maxLines = 4,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        if (dlProgress != null) {
                                            LinearProgressIndicator(
                                                progress = { (dlProgress / 100f).coerceIn(0f, 1f) },
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .height(4.dp)
                                                    .clip(CircleShape),
                                                color = MaterialTheme.colorScheme.primary,
                                                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
                                            )
                                        }
                                        if (available != null) {
                                            val readyToInstall = !upd.downloadedApkPath.isNullOrBlank()
                                            DshPrimaryButton(
                                                label = when {
                                                    dlProgress != null -> "Downloading $dlProgress%…"
                                                    readyToInstall -> "Install ${available.versionTag}"
                                                    else -> "Download & install ${available.versionTag}"
                                                },
                                                icon = DshIcons.Save,
                                                enabled = dlProgress == null,
                                                onClick = {
                                                    if (canAct()) onInstallUpdate { permIntent ->
                                                        if (canAct()) runCatching { installPermLauncher.launch(permIntent) }
                                                            .onFailure {
                                                                onShowMessage("Couldn't open install settings")
                                                            }
                                                    }
                                                },
                                                modifier = Modifier.fillMaxWidth()
                                            )
                                        } else {
                                            DshSecondaryButton(
                                                label = if (upd.isChecking) "Checking…" else "Check for updates",
                                                icon = DshIcons.Refresh,
                                                enabled = !upd.isChecking,
                                                onClick = { if (canAct()) onCheckUpdates() },
                                                modifier = Modifier.fillMaxWidth()
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    item(key = "capture_space") { Spacer(Modifier.height(bottomContentInset)) }
                }
            }
        }
    }

    if (active && page == SettingsPage.Timetable && showClearTimetable) {
        DshConfirmSheet(
            title = "Clear timetable?",
            message = "Remove all imported and manually added classes. Your recordings and notes will be kept.",
            confirmLabel = "Clear all",
            onDismiss = { showClearTimetable = false },
            onConfirm = {
                showClearTimetable = false
                if (activeNow() && page == SettingsPage.Timetable && !ui.isSyncing && !isRecording) onClearTimetable()
            }
        )
    }
    if (active && page == SettingsPage.Home && showMicPicker) {
        MicrophonePickerSheet(
            state = ui.micState,
            isRecording = isRecording,
            hasMicPermission = hasMicPermission,
            onSelectAuto = { if (activeNow() && page == SettingsPage.Home) onSelectAutoMicrophone() },
            onSelectDevice = { if (activeNow() && page == SettingsPage.Home) onSelectMicrophone(it) },
            onRequestBluetoothPermission = { if (activeNow() && page == SettingsPage.Home) onRequestBluetoothPermission() },
            onRefreshDevices = { if (activeNow() && page == SettingsPage.Home) onRefreshAudioInputs() },
            onDismiss = { showMicPicker = false }
        )
    }
}

/** Neutral two-tone badge, as in the original Settings list; accents remain functional. */
@Composable
private fun MistSettingsGlyph(icon: ImageVector, tint: androidx.compose.ui.graphics.Color? = null) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.size(40.dp).background(colors.onSurface.copy(alpha = .075f), RoundedCornerShape(12.dp)),
        contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = tint ?: colors.onSurfaceVariant, modifier = Modifier.size(22.dp))
    }
}
