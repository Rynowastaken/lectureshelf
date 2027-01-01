package com.ryno.classrecorder.ui.screens

import android.media.MediaPlayer
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import com.ryno.classrecorder.ui.theme.pageInk
import com.ryno.classrecorder.ui.theme.rememberPageArrival
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.zIndex
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import com.ryno.classrecorder.ui.components.PillSegment
import com.ryno.classrecorder.ui.components.SegmentedPill
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.ryno.classrecorder.core.ExportProgress
import com.ryno.classrecorder.core.RecordingMerger
import com.ryno.classrecorder.core.RecordingRecord
import com.ryno.classrecorder.ui.ExportFormat
import com.ryno.classrecorder.ui.ExportTarget
import com.ryno.classrecorder.ui.MainUiState
import com.ryno.classrecorder.ui.components.AppSheet
import com.ryno.classrecorder.ui.components.BackdropVeil
import com.ryno.classrecorder.ui.components.BindScrollUnderVeil
import com.ryno.classrecorder.ui.components.DshConfirmSheet
import com.ryno.classrecorder.ui.components.DshIcons
import com.ryno.classrecorder.ui.components.DshPrimaryButton
import com.ryno.classrecorder.ui.components.DshSecondaryButton
import com.ryno.classrecorder.ui.components.EmptyView
import com.ryno.classrecorder.ui.components.GlassIconButton
import com.ryno.classrecorder.ui.components.GlassSurface
import com.ryno.classrecorder.ui.components.ListCardDivider
import com.ryno.classrecorder.ui.components.ListPageCard
import com.ryno.classrecorder.ui.components.ListPageRow
import com.ryno.classrecorder.ui.components.LocalBackdropLayer
import com.ryno.classrecorder.ui.components.QuietTagPill
import com.ryno.classrecorder.ui.components.SearchCapsule
import com.ryno.classrecorder.ui.components.SettingsIcon
import com.ryno.classrecorder.ui.components.SettingsSwitchTile
import com.ryno.classrecorder.ui.components.SheetGroup
import com.ryno.classrecorder.ui.components.rememberSafeSideInsets
import com.ryno.classrecorder.ui.theme.AppShape
import com.ryno.classrecorder.ui.theme.AppSpace
import com.ryno.classrecorder.ui.theme.ClassRecorderTheme
import com.ryno.classrecorder.ui.theme.DshMotion
import com.ryno.classrecorder.ui.theme.GlassTier
import com.ryno.classrecorder.ui.theme.tabular
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Recordings library screen rebuilt in DSH Go's Mist Glass language.
 */
@Composable
fun LibraryScreen(
    ui: MainUiState,
    isActiveTab: Boolean = true,
    onToggleMcp: () -> Unit = {},
    onDeleteRecording: (String) -> Unit,
    onDeleteRecordings: ((Collection<String>) -> Unit)? = null,
    onCombineRecordings: (List<RecordingRecord>, Boolean, () -> Unit) -> Unit = { _, _, _ -> },
    onPrepareExport: (ExportTarget, ExportFormat) -> Unit = { _, _ -> },
    onExportToUri: (Uri, () -> Unit) -> Unit = { _, _ -> },
    onShowMessage: (String) -> Unit = {},
    onOpenPlayback: (RecordingRecord) -> Unit = {},
    topContentInset: Dp = 0.dp,
    onScrolledUnderChange: (Float) -> Unit = {},
    bottomContentInset: Dp = 0.dp,
    onSelectionModeChanged: (Boolean) -> Unit = {},
    onOpenSettings: () -> Unit = {},
    initialSelectionId: String? = null,
    onInitialSelectionConsumed: () -> Unit = {},
    onUpdateNotes: ((String, String, List<String>) -> Unit)? = null,
    allowInlinePlayback: Boolean = true
) {
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val listState = rememberLazyListState()

    var byCourse by rememberSaveable { mutableStateOf(true) }
    var notesId by rememberSaveable { mutableStateOf<String?>(null) }
    var menuId by rememberSaveable { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var selectedCourse by rememberSaveable { mutableStateOf<String?>(null) }
    var showCourseSearch by rememberSaveable { mutableStateOf(false) }
    var playingId by remember { mutableStateOf<String?>(null) }
    var mediaPlayer by remember { mutableStateOf<MediaPlayer?>(null) }
    var playbackJob by remember { mutableStateOf<Job?>(null) }

    var showExportSheet by remember { mutableStateOf(false) }
    var showCombineSheet by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }

    var selectionMode by rememberSaveable { mutableStateOf(false) }
    var selectedIds by rememberSaveable(stateSaver = listSaver<Set<String>, String>(
        save = { it.toList() }, restore = { it.toSet() }
    )) { mutableStateOf<Set<String>>(emptySet()) }
    val exportProgress = ui.exportProgress
    val activeNow by rememberUpdatedState(isActiveTab)
    val playerAllowed = isActiveTab && allowInlinePlayback && !selectionMode
    val playerAllowedNow by rememberUpdatedState(playerAllowed)

    fun stopInlinePlayer() {
        playbackJob?.cancel()
        playbackJob = null
        val mp = mediaPlayer
        mediaPlayer = null
        playingId = null
        if (mp != null) {
            runCatching {
                mp.setOnPreparedListener(null)
                mp.setOnCompletionListener(null)
                mp.setOnErrorListener(null)
            }
            // release is valid in every state, including after async prepare/error.
            runCatching { mp.release() }
        }
    }

    // The departing page can remain visible during a slide, but the player lease ends
    // synchronously with the composition that loses interactivity (before the next frame).
    DisposableEffect(playerAllowed) {
        if (!playerAllowed) stopInlinePlayer()
        onDispose { if (playerAllowed) stopInlinePlayer() }
    }

    LaunchedEffect(ui.recordings, isActiveTab) {
        if (!isActiveTab) return@LaunchedEffect
        if (playingId != null && ui.recordings.none { it.id == playingId }) stopInlinePlayer()
        if (selectedIds.isNotEmpty()) {
            val validIds = ui.recordings.mapTo(HashSet(ui.recordings.size)) { it.id }
            val pruned = selectedIds.filterTo(LinkedHashSet()) { it in validIds }
            if (pruned.size != selectedIds.size) {
                selectedIds = pruned
                if (pruned.isEmpty()) selectionMode = false
            }
        }
    }

    val reportSelection by rememberUpdatedState(onSelectionModeChanged)
    LaunchedEffect(selectionMode, isActiveTab) {
        if (isActiveTab) reportSelection(selectionMode)
    }
    LaunchedEffect(initialSelectionId, isActiveTab) {
        if (isActiveTab && initialSelectionId != null) {
            if (ui.recordings.any { it.id == initialSelectionId && it.status == "completed" }) {
                selectedCourse = null
                query = ""
                selectionMode = true
                selectedIds = setOf(initialSelectionId)
            }
            onInitialSelectionConsumed()
        }
    }
    if (isActiveTab) {
        BackHandler(enabled = selectedCourse != null && !selectionMode) { selectedCourse = null; showCourseSearch = false; query = "" }
        BackHandler(enabled = selectionMode) {
            selectionMode = false
            selectedIds = emptySet()
        }
        BindScrollUnderVeil(listState = listState, onScrolledUnderChange = onScrolledUnderChange)
    }

    LaunchedEffect(isActiveTab) {
        if (!isActiveTab) {
            // Preserve list/query/selection state, not invisible modal windows or editor actions.
            menuId = null
            notesId = null
            showExportSheet = false
            showCombineSheet = false
            showDeleteConfirm = false
        }
    }

    val onDocumentCreated: (Uri?) -> Unit = { uri ->
        if (uri != null && activeNow) {
            onExportToUri(uri) {
                showExportSheet = false
                if (selectionMode) {
                    selectionMode = false
                    selectedIds = emptySet()
                }
            }
        }
    }

    val zipExportLauncher = if (isActiveTab) rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip"),
        onResult = onDocumentCreated
    ) else null

    val audioExportLauncher = if (isActiveTab) rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("audio/mp4"),
        onResult = onDocumentCreated
    ) else null

    fun launchExport(
        target: ExportTarget,
        matchedRecordings: List<RecordingRecord>,
        defaultZipName: String
    ) {
        if (!activeNow || zipExportLauncher == null || audioExportLauncher == null) return
        if (matchedRecordings.isEmpty()) {
            onShowMessage("Selected recordings are no longer available")
            return
        }
        if (matchedRecordings.size == 1) {
            val single = matchedRecordings.first()
            val rawName = File(single.filePath).name
            val safeName = UiFormatters.sanitizePathSegment(rawName, "recording.m4a")
            val suggestedName = if (safeName.endsWith(".m4a", ignoreCase = true)) safeName else "$safeName.m4a"
            onPrepareExport(ExportTarget.Selected(setOf(single.id)), ExportFormat.SINGLE_AUDIO)
            runCatching {
                audioExportLauncher.launch(suggestedName)
            }.onFailure {
                onShowMessage("No app available to save this recording")
            }
        } else {
            onPrepareExport(target, ExportFormat.ZIP)
            runCatching {
                zipExportLauncher.launch(defaultZipName)
            }.onFailure {
                onShowMessage("No app available to save this ZIP")
            }
        }
    }

    val courseCounts = remember(ui.recordings) {
        ui.recordings
            .groupingBy { it.courseName.ifBlank { "Uncategorized" } }
            .eachCount()
            .entries
            .sortedByDescending { it.value }
    }

    val filtered = remember(ui.recordings, query, selectedCourse) {
        LibraryPresentation.filter(ui.recordings, query, selectedCourse)
    }

    val groupedByDay: List<Pair<LocalDate?, List<RecordingRecord>>> = remember(filtered, selectedCourse) {
        if (selectedCourse != null) return@remember filtered.chunked(80).map { null to it }
        filtered.groupBy { UiFormatters.toLocalDate(it.startedAt) }
            .entries
            .sortedByDescending { it.key }
            .map { it.key to it.value }
    }

    fun toggleInlinePlayback(rec: RecordingRecord) {
        if (!playerAllowedNow) return
        if (playingId == rec.id) {
            stopInlinePlayer()
            return
        }
        stopInlinePlayer()
        playbackJob = scope.launch {
            val exists = withContext(Dispatchers.IO) { File(rec.filePath).let { it.isFile && it.length() > 0L } }
            if (!isActive || !playerAllowedNow) return@launch
            if (!exists) {
                onShowMessage("Audio file not found")
                return@launch
            }
            var created: MediaPlayer? = null
            runCatching {
                val mp = MediaPlayer()
                created = mp
                mp.apply {
                    setDataSource(rec.filePath)
                    setOnPreparedListener { prepared ->
                        if (mediaPlayer === prepared && !playerAllowedNow) {
                            stopInlinePlayer()
                        } else if (mediaPlayer === prepared) {
                            runCatching { prepared.start() }.onFailure {
                                stopInlinePlayer()
                                onShowMessage("Couldn't play recording")
                            }
                        } else {
                            runCatching { prepared.release() }
                        }
                    }
                    setOnCompletionListener { completed ->
                        if (mediaPlayer === completed) {
                            playingId = null
                            mediaPlayer = null
                        }
                        runCatching { completed.release() }
                    }
                    setOnErrorListener { failed, _, _ ->
                        if (mediaPlayer === failed) {
                            stopInlinePlayer()
                            onShowMessage("Couldn't play recording")
                        } else {
                            runCatching { failed.release() }
                        }
                        true
                    }
                    prepareAsync()
                }
                if (!isActive) {
                    runCatching { mp.release() }
                    return@launch
                }
                mediaPlayer = mp
                playingId = rec.id
            }.onFailure {
                runCatching { created?.release() }
                if (mediaPlayer === created) {
                    stopInlinePlayer()
                }
                onShowMessage("Couldn't play recording")
            }
        }
    }

    val showSelectionDock = selectionMode && selectedIds.isNotEmpty()
    val bottomDockHeight = maxOf(bottomContentInset, if (showSelectionDock) navBottom + 92.dp else navBottom + 12.dp)
    val reduced = ClassRecorderTheme.reducedMotion
    // Animate the one live tree; outgoing search fields, media controls and destructive
    // actions must never remain active behind a crossfade. Typing is not navigation.
    val courseEntry = rememberPageArrival(selectedCourse, reduced) { _, to -> if (to == null) -1 else 1 }
    val groupEntry = rememberPageArrival(byCourse, reduced) { _, _ -> 0 }
    val groupMotion = Modifier.graphicsLayer { if (!reduced) alpha = pageInk(groupEntry.progress.value) }
    val contentBackdropLayer = rememberGraphicsLayer()

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val (startInset, endInset) = rememberSafeSideInsets(maxWidth)

        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    if (!reduced) {
                        val progress = courseEntry.progress.value
                        alpha = pageInk(progress)
                        translationY = courseEntry.direction * (1f - progress) * 8.dp.toPx()
                    }
                }
                .then(
                    if (showSelectionDock) {
                        Modifier.drawWithContent {
                            contentBackdropLayer.record {
                                this@drawWithContent.drawContent()
                            }
                            drawLayer(contentBackdropLayer)
                        }
                    } else Modifier
                ),
            contentPadding = PaddingValues(
                start = 20.dp + startInset,
                end = 20.dp + endInset,
                top = topContentInset + 8.dp,
                bottom = bottomDockHeight
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "library_toolbar") {
                if (selectionMode) {
                    val allSelected = filtered.isNotEmpty() && filtered.all { it.id in selectedIds }
                    SelectionHeaderRow(selectedIds.size, allSelected,
                        onCancel = { selectionMode = false; selectedIds = emptySet() },
                        onToggleAll = {
                            val visible = filtered.map { it.id }.toSet()
                            selectedIds = if (allSelected) selectedIds - visible else selectedIds + visible
                            if (selectedIds.isEmpty()) selectionMode = false
                        }
                    )
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (selectedCourse != null) {
                            GlassIconButton(icon = DshIcons.ArrowBack, contentDescription = "All courses",
                                onClick = { selectedCourse = null; showCourseSearch = false; query = "" },
                                tier = GlassTier.Pill, iconTint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (selectedCourse == null) Text("Recordings",
                            style = MaterialTheme.typography.headlineLarge.copy(fontSize = 28.sp, lineHeight = 34.sp),
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f).semantics { heading() })
                        else Spacer(Modifier.weight(1f))
                        if (selectedCourse == null) {
                            if (ui.recordings.isNotEmpty()) GlassIconButton(icon = DshIcons.FolderZip,
                                contentDescription = "Export recordings", onClick = { showExportSheet = true }, tier = GlassTier.Pill,
                                iconTint = MaterialTheme.colorScheme.onSurfaceVariant)
                            GlassIconButton(icon = DshIcons.Settings, contentDescription = "Settings", onClick = onOpenSettings,
                                tier = GlassTier.Pill, iconTint = MaterialTheme.colorScheme.onSurfaceVariant)
                        } else {
                            GlassIconButton(icon = if (showCourseSearch) DshIcons.Close else DshIcons.Search,
                                contentDescription = if (showCourseSearch) "Close course search" else "Search course recordings",
                                tier = GlassTier.Pill, iconTint = MaterialTheme.colorScheme.onSurfaceVariant,
                                onClick = { showCourseSearch = !showCourseSearch; if (!showCourseSearch) query = "" })
                        }
                    }
                }
            }
            selectedCourse?.let { course ->
                item(key = "course_heading") {
                    val rows = ui.recordings.filter { LibraryPresentation.course(it) == course }
                    val latest = rows.maxByOrNull { it.startedAt }
                    val contextLabel = listOfNotNull(latest?.room?.takeIf { it.isNotBlank() }?.let { "Room $it" }, latest?.teacher?.takeIf { it.isNotBlank() })
                        .joinToString(" · ").ifBlank { LibraryPresentation.summary(rows) }
                    MistRecordingIdentityHeader(course, contextLabel)
                }
            }
            if (!selectionMode && ui.recordings.isNotEmpty()) {
                if (selectedCourse == null || showCourseSearch || query.isNotBlank()) item(key = "search") {
                    SearchCapsule(query = query, onQueryChange = { query = it.take(1024) },
                        hint = "Search courses, notes, tags", modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp))
                }
                if (selectedCourse == null) item(key = "group_selector") {
                    SegmentedPill(segments = listOf(PillSegment(true, "By course"), PillSegment(false, "By date")),
                        selected = byCourse, onSelect = { byCourse = it }, modifier = Modifier.fillMaxWidth())
                }
            }

            when {
                ui.recordings.isEmpty() -> {
                    item(key = "empty_library") {
                        Spacer(Modifier.height(16.dp))
                        EmptyView(
                            icon = DshIcons.GraphicEq,
                            title = "No recordings yet",
                            message = "Tap Record during class. Your recordings appear here, grouped by course."
                        )
                    }
                }
                filtered.isEmpty() -> {
                    item(key = "empty_filtered") {
                        Spacer(Modifier.height(12.dp))
                        EmptyView(
                            icon = DshIcons.SearchOff,
                            title = "No matching recordings",
                            message = "Try another search or clear the course filter.",
                            actionLabel = "Clear filters",
                            onAction = {
                                query = ""
                                selectedCourse = null
                            },
                            compact = true
                        )
                    }
                }
                byCourse && selectedCourse == null && query.isBlank() && !selectionMode -> {
                    item(key = "course_index") {
                        ListPageCard(modifier = groupMotion, contentPadding = PaddingValues(0.dp)) {
                            val groups = remember(filtered) { LibraryPresentation.groupByCourse(filtered) }
                            groups.entries.forEachIndexed { idx, (name, records) ->
                                if (idx > 0) ListCardDivider(startIndent = 70.dp)
                                ListPageRow(title = name, leading = { MistCourseBadge(name) },
                                    subtitle = LibraryPresentation.summary(records),
                                    subtitleMaxLines = if (LocalConfiguration.current.screenWidthDp / LocalDensity.current.fontScale < 320f) 2 else 1,
                                    onClick = { selectedCourse = name; showCourseSearch = false })
                            }
                        }
                    }
                }
                else -> {
                    itemsIndexed(
                        items = groupedByDay,
                        key = { index, group -> group.first?.toEpochDay()?.toString() ?: "course_rows_$index" }
                    ) { _, (date, dayList) ->
                        ListPageCard(
                            modifier = groupMotion,
                            title = date?.let { LibraryPresentation.dayLabel(it) },
                            contentPadding = PaddingValues(0.dp)
                        ) {
                            dayList.forEachIndexed { idx, rec -> key(rec.id) {
                                if (idx > 0) {
                                    ListCardDivider(startIndent = 70.dp)
                                }
                                RecordingLibraryRow(
                                    rec = rec,
                                    inCourse = selectedCourse != null,
                                    isPlaying = playingId == rec.id,
                                    selectionMode = selectionMode,
                                    isSelected = selectedIds.contains(rec.id),
                                    onRowClick = {
                                        if (selectionMode) {
                                            selectedIds = if (selectedIds.contains(rec.id)) {
                                                selectedIds - rec.id
                                            } else {
                                                selectedIds + rec.id
                                            }
                                            if (selectedIds.isEmpty()) selectionMode = false
                                        } else {
                                            stopInlinePlayer()
                                            onOpenPlayback(rec)
                                        }
                                    },
                                    onRowLongClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                        selectionMode = true
                                        selectedIds = selectedIds + rec.id
                                    },
                                    previewAllowed = allowInlinePlayback,
                                    onTogglePlay = { toggleInlinePlayback(rec) },
                                    onMore = { menuId = rec.id }
                                )
                            } }
                        }
                    }
                    if (!selectionMode && selectedCourse != null) item(key = "export_course") {
                        val course = selectedCourse ?: return@item
                        val courseRows = ui.recordings.filter { LibraryPresentation.course(it) == course }
                        DshSecondaryButton(label = "Export all ${courseRows.size}", icon = DshIcons.Export,
                            modifier = Modifier.fillMaxWidth(), onClick = {
                                launchExport(ExportTarget.Course(course), courseRows, "${UiFormatters.sanitizePathSegment(course)}_recordings.zip")
                            })
                    }
                    if (!selectionMode) item(key = "gesture_hint") {
                        Text("Hold a recording to select it.", color = ClassRecorderTheme.dshColors.textTertiary,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    }
                }
            }
        }

        // Original Mist page mask fades the last 128 dp under the floating dock,
        // whether or not the final list item can scroll further. No hint bleeds below it.
        BackdropVeil(
            fromTop = false,
            solidHeight = navBottom + 88.dp,
            feather = 40.dp.coerceAtMost(maxHeight / 5),
            alpha = 1f,
            modifier = Modifier.align(Alignment.BottomCenter)
        )

        if (showSelectionDock) {
            CompositionLocalProvider(LocalBackdropLayer provides contentBackdropLayer) {
                SelectionDock(
                    selectedCount = selectedIds.size,
                    exportProgress = exportProgress,
                    isCombining = ui.isCombining,
                    onCombineSelected = { showCombineSheet = true },
                    onExportSelected = {
                        val ids = selectedIds
                        val matched = ui.recordings.filter { ids.contains(it.id) }
                        launchExport(
                            target = ExportTarget.Selected(ids),
                            matchedRecordings = matched,
                            defaultZipName = "recordings_selected_${ids.size}.zip"
                        )
                    },
                    onDeleteSelected = { showDeleteConfirm = true },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(
                            start = AppSpace.floatInset + startInset,
                            end = AppSpace.floatInset + endInset,
                            bottom = navBottom + AppSpace.floatInset
                        )
                )
            }
        }
    }

    val menuRecording = ui.recordings.firstOrNull { it.id == menuId }
    if (isActiveTab && menuRecording != null) {
        RecordingOptionsSheet(menuRecording, onDismiss = { menuId = null },
            onOpen = {
                menuId = null
                if (onUpdateNotes != null) notesId = menuRecording.id
                else { stopInlinePlayer(); onOpenPlayback(menuRecording) }
            },
            openLabel = if (onUpdateNotes != null) "Edit notes and tags" else "Open recording and notes",
            onExport = {
                menuId = null
                launchExport(ExportTarget.Selected(setOf(menuRecording.id)), listOf(menuRecording), "recording.zip")
            },
            onCombine = {
                menuId = null; selectedCourse = null; query = ""; selectionMode = true
                selectedIds = setOf(menuRecording.id)
            },
            onDelete = {
                menuId = null; selectedIds = setOf(menuRecording.id); selectionMode = true; showDeleteConfirm = true
            })
    }

    val notesRecording = ui.recordings.firstOrNull { it.id == notesId }
    if (isActiveTab && notesRecording != null && onUpdateNotes != null) {
        NotesEditorSheet(notesRecording.id, notesRecording.notes, notesRecording.tags,
            onSave = { notes, tags -> onUpdateNotes(notesRecording.id, notes, tags); notesId = null },
            onDismiss = { notesId = null })
    }

    if (isActiveTab && showExportSheet) {
        ExportRecordingsSheet(
            totalCount = ui.recordings.size,
            courseCounts = courseCounts.map { it.key to it.value },
            exportProgress = exportProgress,
            onExportAll = {
                launchExport(
                    target = ExportTarget.All,
                    matchedRecordings = ui.recordings,
                    defaultZipName = "class_recordings_all.zip"
                )
            },
            onExportCourse = { course ->
                val matched = ui.recordings.filter {
                    it.courseName.ifBlank { "Uncategorized" } == course
                }
                launchExport(
                    target = ExportTarget.Course(course),
                    matchedRecordings = matched,
                    defaultZipName = "${UiFormatters.sanitizePathSegment(course)}_recordings.zip"
                )
            },
            onDismiss = { showExportSheet = false }
        )
    }

    if (isActiveTab && showCombineSheet) {
        val selectedRecords = remember(selectedIds, ui.recordings) {
            RecordingMerger.defaultOrder(ui.recordings.filter { selectedIds.contains(it.id) })
        }
        if (selectedRecords.size >= 2) {
            CombineRecordingsSheet(
                initialOrder = selectedRecords,
                isCombining = ui.isCombining,
                onCombine = { ordered, deleteOriginals ->
                    stopInlinePlayer()
                    onCombineRecordings(ordered, deleteOriginals) {
                        showCombineSheet = false
                        selectionMode = false
                        selectedIds = emptySet()
                    }
                },
                onDismiss = {
                    if (!ui.isCombining) showCombineSheet = false
                }
            )
        } else {
            showCombineSheet = false
        }
    }

    if (isActiveTab && showDeleteConfirm) {
        DshConfirmSheet(
            title = "Delete ${selectedIds.size} ${if (selectedIds.size == 1) "recording" else "recordings"}?",
            message = "This permanently deletes the selected recordings from this device.",
            confirmLabel = "Delete",
            danger = true,
            onConfirm = {
                val toDelete = selectedIds.toList()
                showDeleteConfirm = false
                selectionMode = false
                selectedIds = emptySet()
                if (playingId != null && playingId in toDelete) {
                    stopInlinePlayer()
                }
                onDeleteRecordings?.invoke(toDelete) ?: toDelete.forEach(onDeleteRecording)
            },
            onDismiss = { showDeleteConfirm = false }
        )
    }
}

@Composable
private fun SelectionHeaderRow(
    selectedCount: Int,
    allSelected: Boolean,
    onCancel: () -> Unit,
    onToggleAll: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        GlassIconButton(
            icon = DshIcons.Close,
            contentDescription = "Exit selection",
            onClick = onCancel,
            tier = GlassTier.Pill,
            visualSize = 40.dp
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = "$selectedCount selected",
            style = MaterialTheme.typography.headlineMedium.tabular(),
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
        DshSecondaryButton(label = if (allSelected) "Deselect all" else "Select all", onClick = onToggleAll)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RecordingLibraryRow(
    rec: RecordingRecord,
    inCourse: Boolean,
    isPlaying: Boolean,
    selectionMode: Boolean,
    isSelected: Boolean,
    onRowClick: () -> Unit,
    onRowLongClick: () -> Unit,
    previewAllowed: Boolean,
    onTogglePlay: () -> Unit,
    onMore: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val dsh = ClassRecorderTheme.dshColors
    val courseTitle = rec.courseName.ifBlank { "Uncategorized" }
    val date = UiFormatters.toLocalDate(rec.startedAt)
    val title = if (inCourse) LibraryPresentation.dayLabel(date) else courseTitle
    val narrow = LocalConfiguration.current.screenWidthDp / LocalDensity.current.fontScale < 320f
    val firstNote = rec.notes.take(512).substringBefore('\n').trim()
    val notePreview = CaptureMarks.parseLine(firstNote)?.second ?: firstNote
    val metaLine = listOfNotNull(UiFormatters.formatClockTime(rec.startedAt),
        LibraryPresentation.durationLabel(rec.durationMs),
        (notePreview.takeIf { it.isNotBlank() } ?: rec.room.takeIf { it.isNotBlank() }).takeUnless { narrow }).joinToString(" · ")

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 68.dp)
            .semantics {
                if (selectionMode) {
                    selected = isSelected
                    toggleableState = ToggleableState(isSelected)
                }
                if (isPlaying) stateDescription = "Playing preview"
            }
            .combinedClickable(
                onClick = onRowClick,
                role = if (selectionMode) Role.Checkbox else Role.Button,
                onClickLabel = if (selectionMode) {
                    if (isSelected) "Deselect recording" else "Select recording"
                } else {
                    "Open recording"
                },
                onLongClick = onRowLongClick,
                onLongClickLabel = "Select recording"
            )
            .padding(start = 16.dp, top = 10.dp, end = 8.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (selectionMode) {
            val checkFill by animateColorAsState(
                if (isSelected) scheme.primary else Color.Transparent,
                animationSpec = DshMotion.quickTween(ClassRecorderTheme.reducedMotion), label = "selectionCheck")
            Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                val outline = RoundedCornerShape(8.dp)
                Box(Modifier.size(28.dp).clip(outline).background(checkFill)
                    .then(if (isSelected) Modifier else Modifier.border(2.dp, dsh.textTertiary, outline)),
                    contentAlignment = Alignment.Center) {
                    if (isSelected) Icon(DshIcons.Check, null, tint = scheme.onPrimary, modifier = Modifier.size(18.dp))
                }
            }
        } else MistCourseBadge(courseTitle, date = date.takeIf { inCourse })

        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium.copy(fontSize = 16.sp, lineHeight = 22.sp),
                color = scheme.onSurface, maxLines = if (narrow) 3 else 1, overflow = TextOverflow.Ellipsis)
            Text(metaLine, style = MaterialTheme.typography.bodyMedium.tabular(), color = dsh.textTertiary,
                maxLines = if (narrow) 2 else 1, overflow = TextOverflow.Ellipsis)
        }

        if (!selectionMode) {
            // At narrow widths, stack—not shrink or remove—the two real actions;
            // the course name and mandatory time/duration can then wrap legibly.
            val actions: @Composable () -> Unit = {
            if (previewAllowed) Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .clickable(
                        role = Role.Button,
                        onClickLabel = if (isPlaying) "Stop preview" else "Preview audio",
                        onClick = onTogglePlay
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (isPlaying) DshIcons.Pause else DshIcons.PlayArrow,
                    contentDescription = if (isPlaying) "Stop preview" else "Preview audio",
                    tint = if (isPlaying) scheme.primary else scheme.onSurfaceVariant,
                    modifier = Modifier.size(22.dp)
                )
            }
            Box(Modifier.size(48.dp).clip(CircleShape).clickable(role = Role.Button,
                onClickLabel = "Options for $courseTitle", onClick = onMore), contentAlignment = Alignment.Center) {
                Icon(DshIcons.MoreVertical, "Options for $courseTitle", tint = dsh.textTertiary, modifier = Modifier.size(20.dp))
            }
            }
            if (narrow) Column(horizontalAlignment = Alignment.CenterHorizontally) { actions() }
            else Row(verticalAlignment = Alignment.CenterVertically) { actions() }
        }
    }
}

@Composable
private fun SelectionDock(
    selectedCount: Int,
    exportProgress: ExportProgress?,
    isCombining: Boolean,
    onCombineSelected: () -> Unit,
    onExportSelected: () -> Unit,
    onDeleteSelected: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isExporting = exportProgress != null
    val isBusy = isExporting || isCombining
    val canCombine = selectedCount >= 2
    GlassSurface(
        modifier = modifier.fillMaxWidth(),
        tier = GlassTier.Chrome,
        shape = RoundedCornerShape(24.dp),
        contentPadding = PaddingValues(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            MistSelectionAction("Combine", DshIcons.CallMerge, enabled = canCombine && !isBusy,
                onClick = onCombineSelected, modifier = Modifier.weight(1f))
            MistSelectionAction("Export", DshIcons.Export, enabled = !isBusy,
                onClick = onExportSelected, modifier = Modifier.weight(1f))
            MistSelectionAction("Delete", DshIcons.DeleteOutline, danger = true, enabled = !isBusy,
                onClick = onDeleteSelected, modifier = Modifier.weight(1f))
        }
    }
}

/** Original Mist Cards uses a letter tile (or date tile in a course), never a generic school glyph. */
@Composable
internal fun MistCourseBadge(course: String, large: Boolean = false, date: LocalDate? = null) {
    val (bg, fg) = ClassRecorderTheme.dshColors.identityPair(course)
    val size = if (large) 52.dp else 40.dp
    Box(Modifier.width(size).heightIn(min = size)
        .clip(RoundedCornerShape(if (large) 17.dp else 13.dp)).background(bg),
        contentAlignment = Alignment.Center) {
        if (date != null) Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(date.dayOfMonth.toString(), color = fg, fontSize = 17.sp, lineHeight = 18.sp,
                fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium.tabular(), maxLines = 1)
            Text(date.month.getDisplayName(TextStyle.SHORT, Locale.US), color = fg, fontSize = 11.sp,
                lineHeight = 12.sp, maxLines = 1)
        } else if (course.isNotBlank()) Text(String(Character.toChars(course.codePointAt(0))),
            color = fg, fontSize = if (large) 23.sp else 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
internal fun MistRecordingIdentityHeader(course: String, subtitle: String, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        MistCourseBadge(course, large = true)
        Column(Modifier.weight(1f)) {
            Text(course, style = MaterialTheme.typography.headlineMedium.copy(fontSize = 24.sp, lineHeight = 30.sp),
                color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.semantics { heading() })
            if (subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp).tabular(),
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun MistSelectionAction(label: String, icon: ImageVector, enabled: Boolean,
    onClick: () -> Unit, modifier: Modifier = Modifier, danger: Boolean = false) {
    val dsh = ClassRecorderTheme.dshColors
    val color = if (!enabled) dsh.textDisabled else if (danger) dsh.danger else MaterialTheme.colorScheme.onSurface
    Column(modifier.defaultMinSize(minHeight = 60.dp).clip(RoundedCornerShape(14.dp))
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
        .padding(vertical = 5.dp, horizontal = 2.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(icon, null, tint = color, modifier = Modifier.size(24.dp))
        Text(label, color = color, fontWeight = FontWeight.SemiBold, fontSize = 13.sp,
            lineHeight = 16.sp, maxLines = 2, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}

@Composable
private fun CombineRecordingsSheet(
    initialOrder: List<RecordingRecord>,
    isCombining: Boolean,
    onCombine: (List<RecordingRecord>, Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    var ordered by remember(initialOrder) { mutableStateOf(initialOrder) }
    var deleteOriginals by remember { mutableStateOf(false) }
    val totalDurationMs = remember(ordered) { ordered.sumOf { it.durationMs.coerceAtLeast(0L) } }
    val dsh = ClassRecorderTheme.dshColors
    val scroll = rememberScrollState()
    val dragScope = rememberCoroutineScope()
    val reduced = ClassRecorderTheme.reducedMotion
    var heldId by remember(initialOrder) { mutableStateOf<String?>(null) }
    var residual by remember(initialOrder) { mutableFloatStateOf(0f) }
    var viewport by remember { mutableStateOf(0f to 0f) }

    AppSheet(
        onDismiss = onDismiss,
        title = "Combine into one recording"
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 520.dp)
                .onGloballyPositioned { coord ->
                    val top = coord.positionInRoot().y
                    viewport = top to top + coord.size.height
                }
                .verticalScroll(scroll)
        ) {
            SheetGroup(title = "Order · ${UiFormatters.formatDuration(totalDurationMs)} total") {
                // Keep the dragged item's pointer-input coroutine alive when its index changes.
                ordered.forEachIndexed { idx, rec -> key(rec.id) {
                    if (idx > 0) ListCardDivider(startIndent = 16.dp)
                    var rowHeight by remember { mutableIntStateOf(1) }
                    var gripTop by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
                    fun move(direction: Int): Boolean {
                        if (isCombining) return false
                        ordered = LibraryPresentation.move(ordered, rec.id, direction) ?: return false
                        return true
                    }
                    val course = rec.courseName.ifBlank { "Uncategorized" }
                    val held = heldId == rec.id
                    val slot by animateFloatAsState(idx.toFloat(),
                        animationSpec = if (held || reduced) snap() else DshMotion.standardTween(), label = "combineSlot")
                    val lift by animateFloatAsState(if (held && !reduced) 1f else 0f,
                        animationSpec = DshMotion.quickTween(reduced), label = "combineLift")
                    val offset by animateFloatAsState(if (held) residual else 0f,
                        animationSpec = if (held || reduced) snap() else DshMotion.standardTween(), label = "combineSettle")
                    val rowShape = AppShape.radiusMd
                    ListPageRow(title = "${idx + 1}. $course", modifier = Modifier
                        .onSizeChanged { rowHeight = it.height }
                        .zIndex(if (held) 1f else 0f)
                        .graphicsLayer {
                            translationY = if (held) residual else offset + (slot - idx) * rowHeight
                            scaleX = 1f + .02f * lift
                            scaleY = scaleX
                            shape = rowShape
                            shadowElevation = 5.dp.toPx() * lift
                        }.then(if (held) Modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh, rowShape) else Modifier),
                        subtitle = "${UiFormatters.formatTimestamp(rec.startedAt)} · ${UiFormatters.formatDuration(rec.durationMs)}",
                        trailing = {
                            Box(Modifier.size(48.dp)
                                .onGloballyPositioned { gripTop = it.positionInRoot().y }
                                .onPreviewKeyEvent { event ->
                                    if (event.type != KeyEventType.KeyDown) false else when (event.key) {
                                        Key.DirectionUp -> move(-1)
                                        Key.DirectionDown -> move(1)
                                        else -> false
                                    }
                                }
                                .focusable(enabled = !isCombining)
                                .semantics {
                                    contentDescription = "Reorder $course, position ${idx + 1} of ${ordered.size}"
                                    customActions = buildList {
                                        if (!isCombining && idx > 0) add(CustomAccessibilityAction("Move up") { move(-1) })
                                        if (!isCombining && idx < ordered.lastIndex) add(CustomAccessibilityAction("Move down") { move(1) })
                                    }
                                }
                                .pointerInput(rec.id, isCombining, initialOrder) {
                                    if (!isCombining) {
                                        var displacement = 0f
                                        var original = emptyList<RecordingRecord>()
                                        fun finish(revert: Boolean) {
                                            if (heldId != rec.id) return
                                            if (revert && original.isNotEmpty()) ordered = original
                                            heldId = null
                                            residual = 0f
                                        }
                                        try {
                                            detectVerticalDragGestures(
                                                onDragStart = {
                                                    if (heldId == null) {
                                                        original = ordered
                                                        displacement = 0f
                                                        residual = 0f
                                                        heldId = rec.id
                                                    }
                                                },
                                                onDragEnd = { finish(false) },
                                                onDragCancel = { finish(true) }
                                            ) { change, amount ->
                                                if (heldId != rec.id) return@detectVerticalDragGestures
                                                change.consume()
                                                displacement += amount
                                                val fingerY = gripTop + change.position.y
                                                val edge = 36.dp.toPx()
                                                if (amount < 0 && fingerY < viewport.first + edge ||
                                                    amount > 0 && fingerY > viewport.second - edge) {
                                                    dragScope.launch { scroll.scrollBy(amount) }
                                                }
                                                val step = rowHeight.toFloat().coerceAtLeast(1f)
                                                while (displacement >= step * .6f && move(1)) displacement -= step
                                                while (displacement <= -step * .6f && move(-1)) displacement += step
                                                displacement = displacement.coerceIn(
                                                    if (ordered.firstOrNull()?.id == rec.id) 0f else -step,
                                                    if (ordered.lastOrNull()?.id == rec.id) 0f else step
                                                )
                                                residual = displacement
                                            }
                                        } finally {
                                            // A changed source list or detached handle cancels only this drag.
                                            finish(true)
                                        }
                                    }
                                }, contentAlignment = Alignment.Center) {
                                Icon(DshIcons.DragHandle, null, tint = dsh.textTertiary)
                            }
                        }, showChevron = false)
                } }
            }

            SheetGroup {
                SettingsSwitchTile(
                    title = "Delete originals after combining",
                    checked = deleteOriginals,
                    onCheckedChange = { next -> if (!isCombining) deleteOriginals = next }
                )
            }

            Spacer(Modifier.height(6.dp))

            DshPrimaryButton(
                label = if (isCombining) "Combining…" else "Combine (${ordered.size})",
                icon = DshIcons.CallMerge,
                enabled = !isCombining && ordered.size >= 2,
                onClick = { onCombine(ordered, deleteOriginals) },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = AppSpace.sheetGutter)
            )
        }
    }
}

@Composable
private fun ExportRecordingsSheet(
    totalCount: Int,
    courseCounts: List<Pair<String, Int>>,
    exportProgress: ExportProgress?,
    onExportAll: () -> Unit,
    onExportCourse: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val dsh = ClassRecorderTheme.dshColors
    val scheme = MaterialTheme.colorScheme
    val isExporting = exportProgress != null
    val primaryLabel = when {
        exportProgress == null -> if (totalCount == 1) "Export (.m4a)" else "Export all ($totalCount · .zip)"
        exportProgress.totalFiles > 1 ->
            "Exporting ${exportProgress.completedFiles}/${exportProgress.totalFiles}…"
        else -> "Exporting…"
    }

    AppSheet(
        onDismiss = onDismiss,
        title = "Export recordings"
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 480.dp)
                .verticalScroll(rememberScrollState())
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = AppSpace.sheetGutter),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "Export one recording as an M4A audio file, or several as a ZIP grouped by course with recording details.",
                    style = MaterialTheme.typography.bodySmall,
                    color = dsh.textTertiary
                )
                if (exportProgress != null && exportProgress.totalFiles > 0) {
                    LinearProgressIndicator(
                        progress = {
                            (exportProgress.completedFiles.toFloat() / exportProgress.totalFiles.toFloat())
                                .coerceIn(0f, 1f)
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(CircleShape),
                        color = scheme.primary,
                        trackColor = scheme.surfaceContainerHighest
                    )
                }
                DshPrimaryButton(
                    label = primaryLabel,
                    icon = if (totalCount == 1) DshIcons.Save else DshIcons.FolderZip,
                    enabled = !isExporting && totalCount > 0,
                    onClick = onExportAll,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            if (courseCounts.size > 1) {
                Spacer(Modifier.height(8.dp))
                SheetGroup(title = "By course") {
                    courseCounts.forEachIndexed { idx, (course, count) ->
                        if (idx > 0) ListCardDivider(startIndent = 60.dp)
                        ListPageRow(
                            title = course,
                            meta = if (count == 1) "1 file · .m4a" else "$count files · .zip",
                            leading = {
                                SettingsIcon(
                                    icon = if (count == 1) DshIcons.Save else DshIcons.FolderZip,
                                    identityKey = course
                                )
                            },
                            onClick = if (!isExporting) {
                                { onExportCourse(course) }
                            } else null
                        )
                    }
                }
            }
        }
    }
}


@Composable
internal fun RecordingOptionsSheet(
    rec: RecordingRecord, onDismiss: () -> Unit, onOpen: () -> Unit,
    onExport: () -> Unit, onCombine: (() -> Unit)?, onDelete: () -> Unit,
    openLabel: String = "Open recording and notes"
) {
    AppSheet(title = rec.courseName.ifBlank { "Recording" }, onDismiss = onDismiss) {
        SheetGroup(title = UiFormatters.formatTimestamp(rec.startedAt)) {
            ListPageRow(title = "Export audio", subtitle = "Save the .m4a file",
                leading = { MistRecordingMenuIcon(DshIcons.Save) }, onClick = onExport, showChevron = false)
            ListCardDivider(startIndent = 70.dp)
            ListPageRow(title = openLabel, leading = { MistRecordingMenuIcon(DshIcons.EditNote) },
                onClick = onOpen, showChevron = false)
            if (onCombine != null) {
                ListCardDivider(startIndent = 70.dp)
                ListPageRow(title = "Combine with others", subtitle = "Choose recordings to combine",
                    leading = { MistRecordingMenuIcon(DshIcons.CallMerge) }, onClick = onCombine, showChevron = false)
            }
            ListCardDivider(startIndent = 70.dp)
            ListPageRow(title = "Delete recording", leading = { SettingsIcon(DshIcons.DeleteOutline, danger = true) },
                onClick = onDelete, showChevron = false)
        }
    }
}

@Composable
private fun MistRecordingMenuIcon(icon: ImageVector) {
    val scheme = MaterialTheme.colorScheme
    val dark = ClassRecorderTheme.surfaces.darkTheme
    val fill = if (dark) Color.White.copy(alpha = .09f) else scheme.onSurface.copy(alpha = .065f)
    Box(Modifier.size(40.dp).clip(RoundedCornerShape(13.dp)).background(fill),
        contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
    }
}
