package com.ryno.classrecorder.ui.screens

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.ryno.classrecorder.core.ScreenshotClassCandidate
import com.ryno.classrecorder.core.UniGentScreenshotOcr
import com.ryno.classrecorder.ui.components.*
import com.ryno.classrecorder.ui.theme.AppShape
import com.ryno.classrecorder.ui.theme.AppSpace
import com.ryno.classrecorder.ui.theme.tabular
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

private val screenshotDays = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")

internal data class ScreenshotReviewRow(
    val id: Int,
    val change: ManualClassChange,
    val recognizedText: String = "",
    val note: String = "",
    val selected: Boolean = false
)

private fun ScreenshotClassCandidate.toReview(id: Int) = ScreenshotReviewRow(
    id = id, change = ManualClassChange(day=day, start=start, end=end, name=name,
        teacher=teacher, room=room), recognizedText=recognizedText, note=note
)

private fun overlaps(a: ManualClassChange, b: ManualClassChange): Boolean {
    if (a.day != b.day) return false
    val a0 = scheduleMinutes(a.start) ?: return false
    val a1 = scheduleMinutes(a.end) ?: return false
    val b0 = scheduleMinutes(b.start) ?: return false
    val b1 = scheduleMinutes(b.end) ?: return false
    return a0 < b1 && b0 < a1
}

/** Advisory preview check; Rust verifies the full batch against the latest storage atomically. */
internal fun screenshotReviewError(row: ScreenshotReviewRow, otherSelected: List<ScreenshotReviewRow>): String? {
    val change = row.change
    change.validationError()?.let { return it }
    for (other in otherSelected) {
        if (other.id != row.id && overlaps(change,other.change)) return "Overlaps another selected class. Adjust the time or deselect it."
    }
    return null
}

internal fun selectValidScreenshotRows(rows: List<ScreenshotReviewRow>): List<ScreenshotReviewRow> {
    val selected = mutableListOf<ScreenshotReviewRow>()
    return rows.map { row ->
        if (screenshotReviewError(row,selected)==null) row.copy(selected=true).also(selected::add)
        else row.copy(selected=false)
    }
}

/** Only significant OCR uncertainty belongs in the agenda. Room and teacher are optional. */
private fun recognitionWarning(row: ScreenshotReviewRow): String? {
    val note = row.note
    val time = note.contains("Class may be cut off", ignoreCase = true) ||
        note.contains("Start time estimated", ignoreCase = true)
    val name = note.contains("Course title is cut off", ignoreCase = true) ||
        note.contains("Course title unreadable", ignoreCase = true)
    return when {
        row.change.name.isBlank() || note.contains("No course name", ignoreCase = true) -> "Name needed"
        time && name -> "Check time and name"
        name -> "Check name"
        note.contains("Class may be cut off", ignoreCase = true) -> "Check class times"
        time -> "Check start time"
        note.contains("Some visible text could not be read", ignoreCase = true) ||
            note.contains("Some text wasn't clear", ignoreCase = true) -> "Check details"
        note.isBlank() || note.startsWith("Times are estimates") ||
            note.startsWith("Check room, instructor") -> null // Optional metadata is not required.
        else -> "Check details"
    }
}

/** Do not guess which of two overlapping OCR detections the student meant. */
internal fun initialScreenshotSelection(rows: List<ScreenshotReviewRow>): List<ScreenshotReviewRow> {
    val valid = rows.filter { it.change.validationError() == null }
    return rows.map { row -> row.copy(selected = recognitionWarning(row) == null &&
        screenshotReviewError(row, valid) == null) }
}

private fun countLabel(n: Int, singular: String, plural: String) = "$n " + if (n == 1) singular else plural

/**
 * A single native photo picker/review controller shared by Settings and Today.
 * Screenshot bitmap data is never persisted; only chosen, reviewed class fields
 * replace the old timetable after explicit confirmation.
 */
@Composable
internal fun rememberUniGentScreenshotImport(
    busy: Boolean,
    onReplace: (List<ManualClassChange>, (String?) -> Unit) -> Unit,
    onMessage: (String) -> Unit
): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val latestBusy by rememberUpdatedState(busy)
    val latestReplace by rememberUpdatedState(onReplace)
    val latestMessage by rememberUpdatedState(onMessage)
    var open by remember { mutableStateOf(false) }
    var scanning by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var sheetError by remember { mutableStateOf<String?>(null) }
    var scanIssue by remember { mutableStateOf<String?>(null) }
    var sourceUri by remember { mutableStateOf<Uri?>(null) }
    var weekSpecific by remember { mutableStateOf(false) }
    var confirming by remember { mutableStateOf(false) }
    var discarding by remember { mutableStateOf(false) }
    var onlyIssues by remember { mutableStateOf(false) }
    var drafts by remember { mutableStateOf<List<ScreenshotReviewRow>>(emptyList()) }
    var editing by remember { mutableStateOf<ScreenshotReviewRow?>(null) }
    var scanJob by remember { mutableStateOf<Job?>(null) }
    var scanGeneration by remember { mutableStateOf(0) }

    fun close() {
        if (saving) return
        scanGeneration++
        scanJob?.cancel()
        scanJob = null
        open = false; scanning = false; drafts = emptyList(); editing = null; sourceUri = null
        sheetError = null; scanIssue = null; confirming = false; discarding = false; onlyIssues = false
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        if (latestBusy || saving) {
            latestMessage("Wait for the timetable update to finish")
            return@rememberLauncherForActivityResult
        }
        scanJob?.cancel()
        val generation = ++scanGeneration
        open = true; scanning = true; drafts = emptyList(); editing = null; sourceUri = uri
        scanIssue = null; sheetError = null; weekSpecific = false; confirming = false; discarding = false; onlyIssues = false
        scanJob = scope.launch {
            try {
                val result = withTimeout(45_000) { UniGentScreenshotOcr.scan(context.applicationContext, uri) }
                if (generation == scanGeneration && open) {
                    drafts = initialScreenshotSelection(result.classes.take(128).mapIndexed { i,candidate -> candidate.toReview(i) })
                    scanIssue = result.issue
                    weekSpecific = result.weekSpecific
                }
            } catch (timeout: TimeoutCancellationException) {
                if (generation == scanGeneration && open) scanIssue = "Couldn't finish reading this image. Try a clear, full timetable screenshot."
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (_: Exception) {
                if (generation == scanGeneration && open) scanIssue = "Couldn't read this screenshot. Choose a clear UniGent weekly timetable."
            } finally {
                if (generation == scanGeneration) scanning = false
            }
        }
    }
    val choose: () -> Unit = {
        if (latestBusy || scanning || saving) latestMessage("Wait for the timetable update to finish")
        else {
            try { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
            catch (_: RuntimeException) { latestMessage("Couldn't open your photos.") }
        }
    }

    if (open) {
        val selected = drafts.filter { it.selected }
        val selectedErrors = selected.any { screenshotReviewError(it, selected) != null }
        val listState = key(scanGeneration) { rememberLazyListState() }
        val draft = editing
        val existingDraft = draft?.let { target -> drafts.any { it.id == target.id } }
        fun addMissing() {
            val id = (drafts.maxOfOrNull { it.id } ?: -1) + 1
            editing = ScreenshotReviewRow(id, ManualClassChange(start = "09:00", end = "10:00"))
        }
        fun requestClose() {
            if (!saving) {
                if (drafts.isNotEmpty()) discarding = true else close()
            }
        }
        fun onBack() {
            if (saving) return
            when {
                editing != null -> editing = null
                confirming -> { confirming = false; sheetError = null }
                discarding -> discarding = false
                else -> requestClose()
            }
        }
        val stage = when {
            draft != null -> "edit"
            confirming -> "confirm"
            discarding -> "discard"
            else -> "review"
        }

        // Back/scrim dismissal returns to the agenda from a nested step, preserving
        // the user's selections and scroll position. Each step owns its sheet anchor.
        key(stage) {
            AppSheet(onDismiss = { onBack() }) {
                Column(Modifier.fillMaxWidth().padding(horizontal = AppSpace.sheetGutter)) {
                    if (draft != null) {
                        ScreenshotClassEditor(draft, existingDraft == true, selected, sourceUri,
                            onBack = { editing = null }, onSave = { changed ->
                                drafts = if (existingDraft == true)
                                    drafts.map { if (it.id == changed.id) changed else it }
                                else drafts + changed
                                sheetError = null
                                editing = null
                            })
                    } else if (confirming) {
                        ReviewHeader("Replace timetable?", back = { onBack() }, enabled = !saving)
                        Column(Modifier.fillMaxWidth().weight(1f, fill = false)
                            .verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text("${countLabel(selected.size, "class", "classes")} will repeat every week and replace all classes on your current timetable.",
                                style = MaterialTheme.typography.bodyLarge)
                            val excluded = drafts.size - selected.size
                            if (excluded > 0) Text(
                                if (excluded == 1) "1 unselected class will be left out." else "$excluded unselected classes will be left out.",
                                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.tertiary)
                            if (weekSpecific) Text("This screenshot is for one week. Alternating weeks won’t be preserved.",
                                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("Your recordings and notes stay as they are.",
                                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            sheetError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        }
                        DshPrimaryButton(if (saving) "Replacing…" else "Replace timetable",
                            modifier = Modifier.fillMaxWidth(), danger = true, enabled = !saving && !latestBusy &&
                                selected.isNotEmpty() && !selectedErrors, onClick = {
                                if (!saving && !latestBusy && selected.isNotEmpty() && !selectedErrors) {
                                    saving = true; sheetError = null
                                    latestReplace(selected.map { it.change }) { error ->
                                        saving = false
                                        if (error == null) close() else sheetError = error
                                    }
                                }
                            })
                    } else if (discarding) {
                        ReviewHeader("Discard review?", back = { onBack() })
                        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("Your screenshot review and edits will be lost. Your current timetable stays unchanged.",
                                modifier = Modifier.padding(vertical = 8.dp),
                                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            DshSecondaryButton("Keep reviewing", modifier = Modifier.fillMaxWidth(),
                                onClick = { discarding = false })
                            DshPrimaryButton("Discard review", modifier = Modifier.fillMaxWidth(), danger = true,
                                onClick = { close() })
                        }
                    } else if (scanning) {
                        ReviewHeader("Reading timetable", close = { close() })
                        Text("Scanning the screenshot on this device…", modifier = Modifier.padding(vertical = 12.dp),
                            style = MaterialTheme.typography.bodyMedium)
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    } else if (drafts.isEmpty()) {
                        ReviewHeader("No classes found", close = { close() })
                        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())
                            .padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(scanIssue ?: "Choose a full weekly UniGent screenshot with weekdays and times visible.",
                                style = MaterialTheme.typography.bodyMedium)
                            TimetableInsetAction("Add class", DshIcons.Add, onClick = { addMissing() })
                        }
                        DshPrimaryButton("Choose screenshot", modifier = Modifier.fillMaxWidth(), onClick = choose)
                    } else {
                        var menu by remember { mutableStateOf(false) }
                        val byDay = remember(drafts) { drafts.groupBy { it.change.day }.toSortedMap() }
                        val issues = remember(drafts) {
                            val valid = drafts.filter { it.change.validationError() == null }
                            val chosen = drafts.filter { it.selected }
                            drafts.associate { row ->
                                val label = when {
                                    row.change.name.isBlank() -> "Name needed"
                                    row.change.validationError() != null -> "Check details"
                                    valid.any { it.id != row.id && (!row.selected || it in chosen) &&
                                        overlaps(row.change, it.change) } -> "Overlapping times"
                                    else -> recognitionWarning(row)
                                }
                                row.id to label
                            }
                        }
                        val issueCount = issues.count { it.value != null }
                        val filtered = onlyIssues && issueCount > 0
                        val summary = if (filtered)
                            "$issueCount to check · ${countLabel(drafts.size, "class", "classes")}"
                        else "${countLabel(drafts.size, "class", "classes")} · ${countLabel(byDay.size, "day", "days")}"
                        ReviewHeader("Review timetable", subtitle = summary,
                            actions = {
                                Box {
                                    IconButton(onClick = { menu = true }) {
                                        Icon(DshIcons.More, contentDescription = "Import options")
                                    }
                                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                        DropdownMenuItem(text = { Text("Choose another screenshot") }, onClick = { menu = false; choose() })
                                        DropdownMenuItem(text = { Text("Select classes that can be imported") }, onClick = {
                                            menu = false; drafts = selectValidScreenshotRows(drafts)
                                        })
                                        DropdownMenuItem(text = { Text("Deselect all") }, onClick = {
                                            menu = false; drafts = drafts.map { it.copy(selected = false) }
                                        })
                                        DropdownMenuItem(text = { Text("Cancel import") }, onClick = { menu = false; requestClose() })
                                    }
                                }
                            })
                        LazyColumn(state = listState, modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
                            contentPadding = PaddingValues(top = 4.dp, bottom = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            item(key = "tools") {
                                BoxWithConstraints(Modifier.fillMaxWidth()) {
                                    @Composable fun FilterAction(modifier: Modifier = Modifier) {
                                        TimetableInsetAction(if (filtered) "Show all classes" else "$issueCount to check",
                                            DshIcons.Checklist, modifier, filterSelected = filtered,
                                            trailingIcon = if (filtered) DshIcons.Check else DshIcons.ChevronRight,
                                            onClick = { onlyIssues = !filtered })
                                    }
                                    @Composable fun AddAction(modifier: Modifier = Modifier) {
                                        TimetableInsetAction("Add class", DshIcons.Add, modifier,
                                            enabled = drafts.size < 128, onClick = { addMissing() })
                                    }
                                    if (issueCount == 0) AddAction()
                                    else if (maxWidth < (340 * LocalDensity.current.fontScale).dp) {
                                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            FilterAction()
                                            AddAction()
                                        }
                                    } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        FilterAction(Modifier.weight(1f))
                                        AddAction(Modifier.weight(1f))
                                    }
                                }
                            }
                            if (scanIssue != null) item(key = "scan-alert") {
                                Text(scanIssue.orEmpty(), style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error)
                            }
                            byDay.forEach { (day, group) ->
                                val visible = group.filter { !filtered || issues[it.id] != null }
                                    .sortedWith(compareBy({ scheduleMinutes(it.change.start) ?: Int.MAX_VALUE }, { it.id }))
                                if (visible.isNotEmpty()) item(key = day) {
                                    ListPageCard(title = screenshotDays.getOrElse(day) { "Unknown day" }) {
                                        visible.forEachIndexed { index, row -> key(row.id) {
                                            if (index > 0) HorizontalDivider(modifier = Modifier.padding(horizontal = 12.dp), thickness = .5.dp,
                                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .45f))
                                            AgendaClassRow(row, issues[row.id],
                                                onToggle = { checked -> drafts = drafts.map { if (it.id == row.id) it.copy(selected = checked) else it } },
                                                onEdit = { editing = row })
                                        } }
                                    }
                                }
                            }
                        }
                        if (selectedErrors) Text("Fix or deselect the conflicting classes to continue.",
                            modifier = Modifier.padding(bottom = 4.dp), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error)
                        DshPrimaryButton("Continue · ${selected.size} selected", onClick = {
                            confirming = true; sheetError = null
                        }, modifier = Modifier.fillMaxWidth(), enabled = !latestBusy && selected.isNotEmpty() && !selectedErrors)
                    }
                }
            }
        }
    }
    return choose
}

@Composable
private fun ReviewHeader(title: String, subtitle: String? = null, back: (() -> Unit)? = null,
    close: (() -> Unit)? = null, enabled: Boolean = true, actions: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (back != null) IconButton(onClick = back, enabled = enabled) {
            Icon(DshIcons.ArrowBack, contentDescription = "Back to review")
        }
        Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
            subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall.tabular(),
                color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        actions()
        if (close != null) IconButton(onClick = close, enabled = enabled) {
            Icon(DshIcons.Close, contentDescription = "Cancel import")
        }
    }
}

@Composable
private fun AgendaClassRow(row: ScreenshotReviewRow, issue: String?, onToggle: (Boolean) -> Unit, onEdit: () -> Unit) {
    val name = row.change.name.ifBlank { "Unnamed class" }
    val scheme = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = row.selected, onCheckedChange = onToggle,
            modifier = Modifier.semantics { contentDescription = "Include $name" })
        Row(Modifier.weight(1f).heightIn(min = 56.dp)
            .clickable(onClickLabel = "Edit $name", role = Role.Button, onClick = onEdit)
            .padding(start = 2.dp, end = 12.dp, top = 7.dp, bottom = 7.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(name, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(listOfNotNull("${row.change.start.ifBlank { "?" }}–${row.change.end.ifBlank { "?" }}",
                    row.change.room.takeIf { it.isNotBlank() }).joinToString(" · "),
                    color = scheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall.tabular(),
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (issue != null) Text(issue, style = MaterialTheme.typography.labelSmall,
                    color = if (row.selected && row.change.validationError() != null || issue == "Overlapping times" && row.selected)
                        scheme.error else scheme.tertiary)
            }
            Icon(DshIcons.ChevronRight, null, Modifier.size(18.dp), tint = scheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ColumnScope.ScreenshotClassEditor(row: ScreenshotReviewRow, existing: Boolean,
    selected: List<ScreenshotReviewRow>, sourceUri: Uri?, onBack: () -> Unit,
    onSave: (ScreenshotReviewRow) -> Unit) {
    var change by remember(row.id) { mutableStateOf(row.change) }
    var showDay by remember { mutableStateOf(false) }
    var showDetails by remember { mutableStateOf(false) }
    var showSource by remember { mutableStateOf(false) }
    var showImage by remember { mutableStateOf(false) }
    var clock by remember { mutableStateOf<String?>(null) }
    val issue = screenshotReviewError(row.copy(change = change), selected)
    val scheme = MaterialTheme.colorScheme
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    fun hideInput() { focus.clearFocus(); keyboard?.hide() }

    ReviewHeader(if (existing) "Edit class" else "Add class", back = onBack)
    Column(Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState())
        .padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (recognitionWarning(row) != null) Text(row.note, color = scheme.tertiary,
            style = MaterialTheme.typography.bodySmall)
        DshTextField(value = change.name, onValueChange = { if (it.length <= 256) change = change.copy(name = it) },
            label = "Course name", modifier = Modifier.semantics { contentDescription = "Course name" })
        ListPageCard {
            ListPageRow(title = "Every ${screenshotDays.getOrElse(change.day) { "week" }}", icon = DshIcons.CalendarMonth,
                onClick = { hideInput(); showDay = !showDay }, trailing = {
                    Icon(if (showDay) DshIcons.ExpandLess else DshIcons.ExpandMore, "Change weekday")
                })
            if (showDay) WeekdayChooser(change.day, true) { change = change.copy(day = it); showDay = false }
        }
        val start = scheduleMinutes(change.start) ?: 9 * 60
        val end = scheduleMinutes(change.end) ?: 10 * 60
        TimeChoicePair(start, end, true,
            onStart = { hideInput(); clock = "start" },
            onEnd = { hideInput(); clock = "end" })
        val detailLabel = listOf(change.room, change.teacher).filter { it.isNotBlank() }.joinToString(" · ")
        ListPageCard {
            ListPageRow(title = "Room and teacher", subtitle = detailLabel.takeIf { it.isNotEmpty() },
                onClick = { showDetails = !showDetails }, trailing = {
                    Icon(if (showDetails) DshIcons.ExpandLess else DshIcons.ExpandMore, null)
                })
            if (showDetails) Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                DshTextField(value = change.room, onValueChange = { if (it.length <= 256) change = change.copy(room = it) }, label = "Room (optional)")
                DshTextField(value = change.teacher, onValueChange = { if (it.length <= 256) change = change.copy(teacher = it) }, label = "Teacher (optional)")
            }
        }
        if (sourceUri != null || row.recognizedText.isNotBlank()) {
            ListPageCard(title = "Source") {
                if (sourceUri != null) ListPageRow(title = "View original screenshot",
                    leading = { SettingsIcon(DshIcons.Image) }, onClick = { hideInput(); showImage = true })
                if (row.recognizedText.isNotBlank()) {
                    if (sourceUri != null) ListCardDivider(startIndent = 70.dp)
                    ListPageRow(title = if (showSource) "Hide detected text" else "Show detected text",
                        leading = { SettingsIcon(DshIcons.EditNote) },
                        trailing = { Icon(if (showSource) DshIcons.ExpandLess else DshIcons.ExpandMore, null) },
                        onClick = { showSource = !showSource })
                    if (showSource) Text(row.recognizedText, modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                        style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
            }
        }
        if (issue != null && (existing || change.name.isNotBlank())) Text(issue, style = MaterialTheme.typography.bodySmall, color = scheme.error)
    }
    DshPrimaryButton(if (row.selected) "Save changes" else "Save and include",
        enabled = issue == null, modifier = Modifier.fillMaxWidth(), onClick = {
            if (issue == null) { hideInput(); onSave(row.copy(change = change, note = "", selected = true)) }
        })
    if (showImage && sourceUri != null) ScreenshotSourceDialog(sourceUri) { showImage = false }
    clock?.let { target ->
        val oldStart = scheduleMinutes(change.start) ?: 9 * 60
        val oldEnd = scheduleMinutes(change.end) ?: 10 * 60
        ClockChoiceDialog(if (target == "start") "Start time" else "End time",
            if (target == "start") oldStart else oldEnd, onDismiss = { clock = null }) { minute ->
            change = if (target == "start") change.copy(start = manualClockLabel(minute),
                end = manualClockLabel((minute + (oldEnd - oldStart).coerceAtLeast(1)).coerceAtMost(1439)))
            else change.copy(end = manualClockLabel(minute))
            clock = null
        }
    }
}

/**
 * On-demand local preview. The temporary picker grant is never persisted; decoding
 * is bounded and runs only while the viewer is open, independently of OCR.
 */
@Composable
private fun ScreenshotSourceDialog(uri: Uri, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var bitmap by remember(uri) { mutableStateOf<Bitmap?>(null) }
    var failed by remember(uri) { mutableStateOf(false) }
    LaunchedEffect(uri) {
        try {
            bitmap = withContext(Dispatchers.IO) {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                    val width = info.size.width
                    val height = info.size.height
                    require(width > 0 && height > 0)
                    val factor = minOf(1.0, 3000.0 / maxOf(width, height),
                        sqrt(6_000_000.0 / (width.toDouble() * height)))
                    decoder.setTargetSize((width * factor).roundToInt().coerceAtLeast(1),
                        (height * factor).roundToInt().coerceAtLeast(1))
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        }
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.widthIn(max = 720.dp).fillMaxWidth(.96f).fillMaxHeight(.94f),
            shape = AppShape.radiusLg, color = MaterialTheme.colorScheme.surfaceContainerHigh, tonalElevation = 0.dp
        ) {
            Column(Modifier.fillMaxSize().padding(12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Original screenshot", style = MaterialTheme.typography.titleLarge,
                            modifier = Modifier.semantics { heading() })
                        if (bitmap != null) Text("Pinch to zoom · Drag to move",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(DshIcons.Close, contentDescription = "Close screenshot")
                    }
                }
                val decoded = bitmap
                if (decoded != null) {
                    ScreenshotPanImage(decoded, Modifier.fillMaxWidth().weight(1f))
                } else Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    if (failed) Text("The screenshot couldn’t be opened. Your edits are still here.",
                        modifier = Modifier.padding(12.dp), style = MaterialTheme.typography.bodyMedium)
                    else CircularProgressIndicator()
                }
            }
        }
    }
}

/** The image starts centered and fitted to the actual dialog viewport. Pan is
 * clamped to the scaled image bounds, so zooming never loses the image offscreen. */
@Composable
private fun ScreenshotPanImage(bitmap: Bitmap, modifier: Modifier = Modifier) {
    var zoom by remember(bitmap) { mutableFloatStateOf(1f) }
    var offset by remember(bitmap) { mutableStateOf(Offset.Zero) }
    val image = remember(bitmap) { bitmap.asImageBitmap() }
    Column(modifier) {
        BoxWithConstraints(
            modifier = Modifier.fillMaxWidth().weight(1f).clipToBounds(),
            contentAlignment = Alignment.Center
        ) {
            val aspect = bitmap.width.toFloat() / bitmap.height
            val fitWidth = minOf(maxWidth, maxHeight * aspect)
            val fitHeight = fitWidth / aspect
            val density = LocalDensity.current
            val fitW = with(density) { fitWidth.toPx() }
            val fitH = with(density) { fitHeight.toPx() }
            val viewportW = with(density) { maxWidth.toPx() }
            val viewportH = with(density) { maxHeight.toPx() }
            fun clampOffset(value: Offset, factor: Float): Offset {
                val x = ((fitW * factor - viewportW) / 2f).coerceAtLeast(0f)
                val y = ((fitH * factor - viewportH) / 2f).coerceAtLeast(0f)
                return Offset(value.x.coerceIn(-x, x), value.y.coerceIn(-y, y))
            }
            LaunchedEffect(fitW, fitH, viewportW, viewportH) {
                offset = clampOffset(offset, zoom)
            }
            // Use a full-viewport gesture surface. The image stays fitted at 1×;
            // pinch zoom retains the point between the fingers, and one-finger
            // panning is available at any magnification above fit.
            Box(Modifier.fillMaxSize().pointerInput(fitW, fitH, viewportW, viewportH) {
                detectTransformGestures(panZoomLock = true) { centroid, pan, change, _ ->
                    val oldZoom = zoom
                    val newZoom = (oldZoom * change).coerceIn(1f, 8f)
                    val center = Offset(viewportW / 2f, viewportH / 2f)
                    val relative = centroid - center
                    offset = if (newZoom == 1f) Offset.Zero else
                        clampOffset(relative + pan - (relative - offset) * (newZoom / oldZoom), newZoom)
                    zoom = newZoom
                }
            }, contentAlignment = Alignment.Center) {
                Image(bitmap = image, contentDescription = "Selected timetable screenshot",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.size(fitWidth, fitHeight).graphicsLayer {
                        scaleX = zoom
                        scaleY = zoom
                        translationX = offset.x
                        translationY = offset.y
                    })
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DshSecondaryButton("Fit to screen", labelMaxLines = 2, onClick = { zoom = 1f; offset = Offset.Zero },
                enabled = zoom > 1.001f, modifier = Modifier.weight(1f))
            DshSecondaryButton("Zoom in", onClick = { zoom = (zoom * 2f).coerceAtMost(8f); offset = Offset.Zero },
                enabled = zoom < 8f, modifier = Modifier.weight(1f))
        }
    }
}
