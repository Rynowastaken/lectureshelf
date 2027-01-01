package com.ryno.classrecorder.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.mapSaver
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.ryno.classrecorder.core.CourseSlot
import com.ryno.classrecorder.core.UnifiedSchedule
import com.ryno.classrecorder.ui.components.AppSheet
import com.ryno.classrecorder.ui.components.SheetGroup
import com.ryno.classrecorder.ui.components.ListPageRow
import com.ryno.classrecorder.ui.components.SettingsIcon
import com.ryno.classrecorder.ui.components.ListCardDivider
import com.ryno.classrecorder.service.RecorderState
import com.ryno.classrecorder.ui.components.DshConfirmSheet
import com.ryno.classrecorder.ui.components.DshIcons
import com.ryno.classrecorder.ui.components.DshPrimaryButton
import com.ryno.classrecorder.ui.components.DshSecondaryButton
import com.ryno.classrecorder.ui.components.GlassSurface
import com.ryno.classrecorder.ui.theme.AppShape
import com.ryno.classrecorder.ui.theme.ClassRecorderTheme
import com.ryno.classrecorder.ui.theme.GlassTier
import com.ryno.classrecorder.ui.theme.tabular
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlin.math.abs
import kotlin.math.sqrt

// The library's storage category is not a live title or a selectable class.
internal fun liveCaptureCourseName(raw: String): String? = raw.trim().takeIf {
    it.isNotBlank() && !it.equals("Uncategorized", ignoreCase = true)
}

internal data class CaptureCourseOption(val course: CourseSlot, val slot: String, val whenLabel: String)
private val captureDays = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")

// Keep the persisted period identity, never group by display name alone. Some
// providers repeat an identical course+period on multiple weekdays.
internal fun captureCourseOptions(schedule: UnifiedSchedule?): List<CaptureCourseOption> {
    val occurrences = linkedMapOf<Pair<CourseSlot, String>, MutableMap<String, MutableSet<Int>>>()
    schedule?.slots?.forEach { row ->
        row.days.take(7).forEachIndexed { day, course ->
            if (course != null && liveCaptureCourseName(course.name) != null) {
                val time = UiFormatters.formatTimeRange(row.time)
                occurrences.getOrPut(course to row.slot) { linkedMapOf() }
                    .getOrPut(time) { linkedSetOf() }.add(day)
            }
        }
    }
    return occurrences.map { (key, byTime) ->
        val whenLabel = byTime.entries.sortedWith(compareBy<Map.Entry<String, Set<Int>>> { it.value.min() }.thenBy { it.key })
            .joinToString(" · ") { (time, days) ->
                listOf(days.sorted().joinToString("/") { captureDays[it] }, time)
                    .filter(String::isNotBlank).joinToString(" ")
            }
        CaptureCourseOption(key.first, key.second, whenLabel)
    }
        .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { option: CaptureCourseOption -> option.course.name }
            .thenBy { it.whenLabel }.thenBy { it.course.room }.thenBy { it.course.teacher }.thenBy { it.slot })
}

internal data class CaptureIdentity(
    val id: String, val course: CourseSlot?, val slot: String, val paused: Boolean,
    val mic: String?, val fallback: Boolean, val startedAt: Long,
)
private fun RecorderState.identity() = activeRecording?.takeIf { isRecording }?.let {
    CaptureIdentity(it.id, liveCaptureCourseName(it.courseName)?.let { name -> CourseSlot(name, it.teacher, it.room) },
        it.slot, isPaused, activeMicLabel?.takeIf(String::isNotBlank), isMicFallback, it.startedAt)
}

// Match Mist’s grid-row reveal: the dock stays anchored as the panel grows above it.
private val CaptureOpenEasing = CubicBezierEasing(.2f, .8f, .2f, 1f)
private val CaptureCloseEasing = CubicBezierEasing(.8f, 0f, .8f, .2f) // reversed open curve

private fun captureEnter(reduced: Boolean): EnterTransition = if (reduced) EnterTransition.None else
    expandVertically(tween(280, easing = CaptureOpenEasing), expandFrom = Alignment.Bottom) +
        fadeIn(tween(280, easing = CaptureOpenEasing))

private fun captureExit(reduced: Boolean): ExitTransition = if (reduced) ExitTransition.None else
    shrinkVertically(tween(240, easing = CaptureCloseEasing), shrinkTowards = Alignment.Bottom) +
        fadeOut(tween(240, easing = CaptureCloseEasing))

/** Shared by Today, Schedule and Recordings. Recording never navigates away from current work. */
@Composable
fun InlineCaptureStrip(
    recorderState: StateFlow<RecorderState>,
    schedule: UnifiedSchedule?,
    onAssignCourse: (String, CourseSlot?, String) -> Unit,
    microphoneSheet: @Composable (String, String?, () -> Unit) -> Unit,
    onTogglePause: () -> Unit,
    onDiscardRecording: () -> Unit,
    modifier: Modifier = Modifier,
    activeNotes: String = "",
    onAddMark: (String, Long, String) -> Unit,
    onStopRecording: (() -> Unit)? = null,
    foldContext: String = "",
    bottomSpacing: Dp = 0.dp,
) {
    val identity by remember(recorderState) {
        recorderState.map { it.identity() }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = recorderState.value.identity())
    val reduced = ClassRecorderTheme.reducedMotion
    val visibility = remember { MutableTransitionState(false) }
    val live = identity
    visibility.targetState = live != null

    // Keep the final *presentation* only while closing. Never retain or delay a service action.
    var previous by remember(recorderState) { mutableStateOf<CaptureIdentity?>(null) }
    var previousNotes by remember(recorderState) { mutableStateOf("") }
    val settledClosed = visibility.isIdle && !visibility.currentState
    SideEffect {
        if (live != null) {
            previous = live
            previousNotes = activeNotes
        } else if (settledClosed) {
            previous = null
            previousNotes = ""
        }
    }

    AnimatedVisibility(visibleState = visibility, modifier = modifier,
        enter = captureEnter(reduced), exit = captureExit(reduced)) {
        val session = live ?: previous
        if (session != null) key(session.id) {
            CapturePanel(
                session = session, recorderState = recorderState, schedule = schedule,
                onAssignCourse = onAssignCourse, microphoneSheet = microphoneSheet,
                interactive = live != null, notes = if (live != null) activeNotes else previousNotes,
                onTogglePause = onTogglePause, onDiscardRecording = onDiscardRecording,
                onAddMark = onAddMark, onStopRecording = onStopRecording,
                foldContext = foldContext, modifier = Modifier.padding(bottom = bottomSpacing)
            )
        }
    }
}

// Claude's final Mist Cards prototype (artifact RFGrArV7eLxDubAxSdkugf)
// has one strip growing upward from an anchored 64dp transport. The underlying
// page, nav capsule and Record/Stop circle never get replaced by a new screen.
@Composable
private fun CapturePanel(
    session: CaptureIdentity, recorderState: StateFlow<RecorderState>, interactive: Boolean,
    schedule: UnifiedSchedule?, onAssignCourse: (String, CourseSlot?, String) -> Unit,
    microphoneSheet: @Composable (String, String?, () -> Unit) -> Unit,
    notes: String, onTogglePause: () -> Unit, onDiscardRecording: () -> Unit,
    onAddMark: (String, Long, String) -> Unit, onStopRecording: (() -> Unit)?,
    foldContext: String, modifier: Modifier
) {
    // Each instance is keyed by recording ID. A navigation change folds the
    // panel as in the prototype, while the recorder and unsaved drafts survive.
    var expanded by rememberSaveable(foldContext) { mutableStateOf(false) }
    var lastMark by rememberSaveable(foldContext) { mutableStateOf<Long?>(null) }
    var coursePicker by rememberSaveable { mutableStateOf(false) }
    var micPicker by rememberSaveable { mutableStateOf(false) }
    var discard by rememberSaveable { mutableStateOf(false) }
    var markRequest by remember { mutableIntStateOf(0) }
    var editingAt by rememberSaveable { mutableStateOf<Long?>(null) }
    var drafts by rememberSaveable(stateSaver = mapSaver(
        save = { value: Map<String, String> -> value },
        restore = { value -> value.mapValues { it.value as String } }
    )) { mutableStateOf(emptyMap<String, String>()) }
    val saving = remember { mutableStateMapOf<Long, Boolean>() }
    val scope = rememberCoroutineScope()
    val marks = remember(notes) { notes.lineSequence().mapNotNull(CaptureMarks::parseLine).toList().asReversed() }
    val rows = remember(marks) { captureTimestampRows(marks) }
    val reduced = ClassRecorderTheme.reducedMotion
    fun owns() = interactive && ownsCaptureSession(recorderState.value, session.id)

    val wave = rememberLiveSamples(recorderState, session.id)
    val seconds = remember(recorderState, session.id) {
        recorderState.filter { ownsCaptureSession(it, session.id) }
            .map { it.elapsedMs / 1000L }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = recorderState.value.elapsedMs / 1000L)
    fun fold() { expanded = false; lastMark = null }
    fun toggle() {
        if (!owns()) return
        if (expanded) fold() else { expanded = true; lastMark = null }
    }
    fun mark() {
        val now = recorderState.value
        if (ownsCaptureSession(now, session.id) && interactive) {
            val at = now.elapsedMs.coerceAtLeast(0L) / 1000L * 1000L
            onAddMark(session.id, at, "")
            lastMark = at
            markRequest++
        }
    }
    fun updateDraft(at: Long, text: String) {
        if (owns()) drafts = drafts + (at.toString() to text.take(1_000))
    }
    fun openDraft(at: Long) {
        if (owns() && captureNoteEditable(marks, at, saving[at] == true)) editingAt = at
    }
    fun saveDraft(at: Long): Boolean {
        if (!owns() || !captureNoteEditable(marks, at, saving[at] == true)) return false
        val text = drafts[at.toString()].orEmpty().trim()
        if (text.isBlank()) {
            if (lastMark == at) lastMark = null
            return true
        }
        saving[at] = true
        onAddMark(session.id, at, text)
        // Keep the draft until the database actually confirms it. If a
        // write is delayed or fails, the user can retry without losing text.
        scope.launch { delay(4_000L); saving.remove(at) }
        return true
    }
    LaunchedEffect(marks) {
        val done = marks.filter { it.second.isNotBlank() }.map { it.first }
            .filter { at -> marks.none { it.first == at && it.second.isBlank() } }
        if (done.isNotEmpty()) {
            drafts = drafts - done.map(Long::toString).toSet()
            done.forEach { saving.remove(it) }
            if (lastMark in done) lastMark = null
            if (editingAt in done) editingAt = null
        }
    }
    LaunchedEffect(lastMark, markRequest, expanded, editingAt) {
        val at = lastMark ?: return@LaunchedEffect
        if (!expanded && editingAt != at) {
            delay(6_000L)
            if (drafts[at.toString()].isNullOrBlank()) lastMark = null
        }
    }
    LaunchedEffect(editingAt, marks) {
        val at = editingAt
        if (at != null && !captureNoteEditable(marks, at, saving[at] == true)) editingAt = null
    }
    LaunchedEffect(interactive) {
        if (!interactive) { coursePicker = false; micPicker = false; discard = false; editingAt = null }
    }
    BackHandler(enabled = interactive && expanded && !coursePicker && !micPicker && !discard && editingAt == null) { fold() }

    GlassSurface(
        modifier = modifier.fillMaxWidth().then(
            if (interactive) Modifier else Modifier.clearAndSetSemantics {}.pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                }
            }
        ),
        tier = GlassTier.Chrome, shape = RoundedCornerShape(32.dp),
        contentPadding = PaddingValues(0.dp)
    ) {
        Column(Modifier.fillMaxWidth()) {
            AnimatedVisibility(visible = expanded, enter = captureEnter(reduced), exit = captureExit(reduced)) {
                ExpandedCaptureBody(
                    session, wave, rows,
                    drafts = drafts, saving = saving, interactive = interactive && expanded,
                    onOpenDraft = ::openDraft, onSaveDraft = { saveDraft(it) },
                    onChooseCourse = { if (owns()) coursePicker = true },
                    onChooseMic = { if (owns()) micPicker = true },
                    onDiscard = { if (owns()) discard = true }, onCollapse = ::fold
                )
            }
            CaptureTransport(
                session, seconds, wave, expanded, interactive,
                onToggle = ::toggle,
                onMark = ::mark,
                onPause = {
                    if (owns() && recorderState.value.isPaused == session.paused) onTogglePause()
                },
                onStop = onStopRecording?.let { action -> { if (owns()) action() } }
            )
            if (!expanded) lastMark?.let { at ->
                val persisted = marks.any { it.first == at && it.second.isBlank() }
                CaptureNotePrompt(
                    at = at, value = drafts[at.toString()].orEmpty(),
                    compact = true, enabled = interactive && persisted && saving[at] != true,
                    pending = saving[at] == true || !persisted,
                    onOpen = { openDraft(at) }, onSave = { saveDraft(at) },
                    modifier = Modifier.padding(start = 16.dp, end = 8.dp, bottom = 10.dp)
                )
            }
        }
    }

    // The floating recorder stays in place while a dedicated IME-safe composer
    // edits its timestamp. No keyboard insets or focus can displace the dock.
    if (interactive) editingAt?.let { at ->
        if (captureNoteEditable(marks, at, saving[at] == true)) key(at) {
            val beforeEdit = rememberSaveable { drafts[at.toString()].orEmpty() }
            CaptureNoteComposer(
                at = at, value = drafts[at.toString()].orEmpty(),
                onChange = { updateDraft(at, it) },
                onSave = { if (saveDraft(at)) editingAt = null },
                onCancel = {
                    updateDraft(at, beforeEdit)
                    editingAt = null
                },
                // System Back dismisses the keyboard first; if the composer is
                // dismissed afterwards keep the unsaved draft on its timestamp.
                onDismiss = { editingAt = null }
            )
        }
    }
    if (interactive && micPicker) microphoneSheet(session.id, session.mic) { micPicker = false }
    if (interactive && coursePicker) {
        val options = remember(schedule) { captureCourseOptions(schedule) }
        val latestOptions by rememberUpdatedState(options)
        CaptureCourseSheet(options, session.course, session.slot, onSelect = { option ->
            coursePicker = false
            if (owns() && (option == null || option in latestOptions)) {
                onAssignCourse(session.id, option?.course, option?.slot.orEmpty())
            }
        }, onDismiss = { coursePicker = false })
    }
    if (interactive && discard) {
        DshConfirmSheet(
            title = "Discard recording?",
            message = "This deletes the current recording and its notes. You can't undo this.",
            confirmLabel = "Discard", cancelLabel = "Keep recording",
            onConfirm = { discard = false; if (owns()) onDiscardRecording() },
            onDismiss = { discard = false }
        )
    }
}

/** Only an existing, unsaved marker in this take can accept a new caption. */
internal fun captureNoteEditable(marks: List<Pair<Long, String>>, at: Long, pending: Boolean): Boolean =
    !pending && marks.any { it.first == at && it.second.isBlank() }

internal data class CaptureTimestampRow(val key: String, val position: Long, val caption: String)

internal fun captureTimestampRows(marks: List<Pair<Long, String>>): List<CaptureTimestampRow> {
    val occurrences = mutableMapOf<Long, Int>()
    return marks.asReversed().map { (position, caption) ->
        val occurrence = occurrences[position] ?: 0
        occurrences[position] = occurrence + 1
        CaptureTimestampRow("mark:$position:$occurrence", position, caption)
    }.asReversed()
}

internal fun captureSwipeExpands(expanded: Boolean, verticalDelta: Float, threshold: Float): Boolean? = when {
    !expanded && verticalDelta <= -threshold -> true
    expanded && verticalDelta >= threshold -> false
    else -> null
}

private fun Modifier.captureSwipe(expanded: Boolean, enabled: Boolean, onToggle: () -> Unit): Modifier =
    if (!enabled) this else pointerInput(expanded, enabled) {
        var distance = 0f
        detectVerticalDragGestures(
            onDragStart = { distance = 0f },
            onVerticalDrag = { change, dy -> distance += dy; change.consume() },
            onDragEnd = { if (captureSwipeExpands(expanded, distance, 28.dp.toPx()) != null) onToggle() }
        )
    }

@Composable
private fun ExpandedCaptureBody(
    session: CaptureIdentity,
    wave: CaptureSamples,
    rows: List<CaptureTimestampRow>,
    drafts: Map<String, String>,
    saving: Map<Long, Boolean>,
    interactive: Boolean,
    onOpenDraft: (Long) -> Unit,
    onSaveDraft: (Long) -> Unit,
    onChooseCourse: () -> Unit,
    onChooseMic: () -> Unit,
    onDiscard: () -> Unit,
    onCollapse: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val dsh = ClassRecorderTheme.dshColors
    val maxHeight = (LocalConfiguration.current.screenHeightDp.dp - 236.dp).coerceAtLeast(112.dp)
    Column(
        Modifier.fillMaxWidth().heightIn(max = maxHeight).verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 10.dp, top = 14.dp, bottom = 10.dp)
    ) {
        // Exact prototype rxh on normal screens: identity badge, course
        // and start time, trash and chevron. At large text/narrow width the
        // course uses the full row so its name does not break mid-word.
        val denseHeader = LocalConfiguration.current.screenWidthDp < 340 ||
            LocalDensity.current.fontScale > 1.25f
        val courseName = session.course?.name
        val (bg, fg) = if (courseName != null) dsh.identityPair(courseName)
            else scheme.primaryContainer to scheme.onPrimaryContainer
        val time = UiFormatters.formatClockTime(session.startedAt)
        val status = if (time.isBlank()) {
            if (session.paused) "Paused" else "Recording"
        } else if (session.paused) "Paused, started $time" else "Recording since $time"
        @Composable fun CourseBadge() {
            Box(Modifier.size(40.dp).clip(RoundedCornerShape(13.dp)).background(bg),
                contentAlignment = Alignment.Center) {
                if (courseName != null && courseName.isNotEmpty()) Text(
                    String(Character.toChars(courseName.codePointAt(0))),
                    color = fg, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 1
                ) else Icon(DshIcons.Mic, null, tint = fg, modifier = Modifier.size(21.dp))
            }
        }
        @Composable fun CourseLabel(modifier: Modifier = Modifier) {
            Text(courseName ?: "Choose course", modifier,
                style = MaterialTheme.typography.titleMedium,
                color = scheme.onSurface, fontWeight = FontWeight.SemiBold,
                maxLines = if (denseHeader) 4 else 2, overflow = TextOverflow.Ellipsis)
        }
        @Composable fun CourseStatus(modifier: Modifier = Modifier) {
            Text(status, modifier, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
        }
        @Composable fun Actions() {
            CaptureAction(DshIcons.DeleteOutline, "Discard recording", onDiscard,
                tint = dsh.danger, enabled = interactive)
            CaptureAction(DshIcons.ExpandMore, "Collapse recorder", onCollapse, enabled = interactive)
        }
        val courseClick = Modifier.heightIn(min = 48.dp).clip(AppShape.radiusMd)
            .clickable(enabled = interactive, role = Role.Button,
                onClickLabel = "Choose course for this recording", onClick = onChooseCourse)
        if (denseHeader) {
            Column(Modifier.fillMaxWidth().captureSwipe(expanded = true, enabled = interactive, onToggle = onCollapse)) {
                Row(Modifier.fillMaxWidth().then(courseClick), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    CourseBadge()
                    CourseLabel(Modifier.weight(1f))
                }
                Row(Modifier.fillMaxWidth().padding(top = 2.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    CourseStatus(Modifier.weight(1f))
                    Actions()
                }
            }
        } else {
            Row(Modifier.fillMaxWidth().captureSwipe(expanded = true, enabled = interactive, onToggle = onCollapse),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(Modifier.weight(1f).then(courseClick), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    CourseBadge()
                    Column(Modifier.weight(1f)) {
                        CourseLabel()
                        CourseStatus()
                    }
                }
                Actions()
            }
        }

        // The original 96px waveform is not an invented signal. Both compact
        // and expanded presentations use the same real recorder ring.
        CaptureTrace(wave, if (session.paused) dsh.warning else dsh.danger,
            Modifier.fillMaxWidth().padding(top = 18.dp, end = 6.dp, bottom = 14.dp).height(96.dp)
                .captureSwipe(expanded = true, enabled = interactive, onToggle = onCollapse)
                .semantics { contentDescription = if (session.paused) "Paused audio level" else "Live audio level" },
            paused = session.paused)

        // The prototype's course selector uses a quiet inset, a small
        // tinted identity tile, and a disclosure chevron. Extend that same
        // visual language here without suggesting a mid-recording route change.
        Row(Modifier.fillMaxWidth().padding(end = 6.dp, bottom = 10.dp)
            .heightIn(min = 54.dp).clip(RoundedCornerShape(14.dp))
            .background(scheme.onSurface.copy(alpha = if (ClassRecorderTheme.surfaces.darkTheme) .075f else .045f))
            .clickable(enabled = interactive, role = Role.Button,
                onClickLabel = "Choose microphone for next recording", onClick = onChooseMic)
            .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.size(32.dp).clip(RoundedCornerShape(10.dp))
                .background(if (session.fallback) dsh.warning.copy(alpha = .18f) else scheme.primaryContainer),
                contentAlignment = Alignment.Center) {
                Icon(DshIcons.Mic, null,
                    tint = if (session.fallback) (if (ClassRecorderTheme.surfaces.darkTheme) dsh.onWarningContainer else dsh.warning) else scheme.onPrimaryContainer,
                    modifier = Modifier.size(18.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(session.mic?.let { if (session.fallback) "Using $it instead" else "Using $it" }
                    ?: "Unknown microphone",
                    color = scheme.onSurface, fontWeight = FontWeight.SemiBold,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 3, overflow = TextOverflow.Ellipsis)
                Text("Choose mic for next recording", color = scheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall)
            }
            Icon(DshIcons.ExpandMore, null, tint = dsh.textTertiary, modifier = Modifier.size(20.dp))
        }
        if (rows.isEmpty()) {
            Text("Tap the bookmark to add a timestamped note.",
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp),
                color = scheme.onSurfaceVariant,
                modifier = Modifier.padding(end = 6.dp, top = 2.dp, bottom = 6.dp))
        } else {
            LazyColumn(Modifier.fillMaxWidth().padding(end = 6.dp).heightIn(max = 150.dp)) {
                items(rows, key = { it.key }) { mark ->
                    if (mark.caption.isBlank()) CaptureNotePrompt(
                        mark.position, drafts[mark.position.toString()].orEmpty(),
                        compact = false, enabled = interactive && saving[mark.position] != true,
                        pending = saving[mark.position] == true,
                        onOpen = { onOpenDraft(mark.position) }, onSave = { onSaveDraft(mark.position) }
                    ) else Row(Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CaptureTimestampChip(mark.position)
                        Column(Modifier.weight(1f)) {
                            Text(mark.caption, style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp),
                                modifier = Modifier.padding(vertical = 10.dp))
                            HorizontalDivider(color = scheme.outlineVariant, thickness = .5.dp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CaptureTimestampChip(position: Long) {
    val scheme = MaterialTheme.colorScheme
    Box(Modifier.heightIn(min = 32.dp).widthIn(min = 58.dp).clip(RoundedCornerShape(8.dp))
        .background(scheme.primaryContainer).padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center) {
        Text(UiFormatters.formatDuration(position), style = MaterialTheme.typography.labelLarge
            .copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold).tabular(),
            color = scheme.onPrimaryContainer)
    }
}

/**
 * The rest-state note still looks like Claude's inline timestamp notebook.
 * Focusing a text field in the edge-to-edge floating dock lets the keyboard
 * cover it on Android; move only actual editing into the composer window.
 */
@Composable
private fun CaptureNotePrompt(
    at: Long, value: String, compact: Boolean, enabled: Boolean, pending: Boolean,
    onOpen: () -> Unit, onSave: () -> Unit, modifier: Modifier = Modifier
) {
    val scheme = MaterialTheme.colorScheme
    Row(modifier.fillMaxWidth().heightIn(min = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        CaptureTimestampChip(at)
        Column(Modifier.weight(1f)) {
            Box(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .clip(RoundedCornerShape(12.dp))
                .then(if (compact) Modifier.background(scheme.surfaceContainerHigh) else Modifier)
                .clickable(enabled = enabled, role = Role.Button, onClickLabel = "Edit note", onClick = onOpen)
                .semantics { contentDescription = "Note at " + UiFormatters.formatDuration(at) }
                .padding(horizontal = if (compact) 14.dp else 0.dp, vertical = 9.dp),
                contentAlignment = Alignment.CenterStart) {
                Text(value.ifEmpty { if (pending) "Adding timestamp…" else "Add a note…" },
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp),
                    color = if (value.isEmpty()) scheme.onSurfaceVariant else scheme.onSurface,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (!compact) HorizontalDivider(color = scheme.outlineVariant, thickness = .5.dp)
        }
        if (compact || value.isNotBlank()) CaptureAction(DshIcons.Check, "Done",
            onSave, enabled = enabled)
    }
}

internal data class CaptureComposerLayout(
    val compact: Boolean, val showHeader: Boolean, val sideBySide: Boolean, val scrollWholeCard: Boolean
)

/** Adapt to the actual safe viewport, never a guessed keyboard height. */
internal fun captureComposerLayout(heightDp: Float, widthDp: Float, fontScale: Float): CaptureComposerLayout {
    val scale = fontScale.coerceIn(1f, 1.5f)
    val shallow = heightDp < 148f * scale
    val sideBySide = shallow && widthDp >= 430f * scale
    return CaptureComposerLayout(compact = heightDp < 200f * scale,
        showHeader = !shallow, sideBySide = sideBySide,
        scrollWholeCard = !sideBySide && heightDp < 110f * scale)
}

/**
 * IME-safe, session-local note editor. The platform dialog owns keyboard focus
 * while the recorder, waveform, timeline and transport retain their normal
 * bounds behind it. The independent layout reserves the *union* of safe drawing
 * and keyboard insets; the footer remains outside the scrollable edit area.
 */
@Composable
private fun CaptureNoteComposer(
    at: Long, value: String, onChange: (String) -> Unit,
    onSave: () -> Unit, onCancel: () -> Unit, onDismiss: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val keyboard = LocalSoftwareKeyboardController.current
    Dialog(onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false, dismissOnClickOutside = false)) {
        val focusRequester = remember { FocusRequester() }
        val editorKeyboard = LocalSoftwareKeyboardController.current ?: keyboard
        LaunchedEffect(focusRequester) {
            withFrameNanos { }
            focusRequester.requestFocus()
            withFrameNanos { }
            editorKeyboard?.show()
        }
        BoxWithConstraints(Modifier.fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing.union(WindowInsets.ime))
            .padding(horizontal = 14.dp, vertical = 8.dp),
            contentAlignment = Alignment.BottomCenter) {
            val layout = captureComposerLayout(maxHeight.value, maxWidth.value, LocalDensity.current.fontScale)
            val padding = if (layout.compact) 8.dp else 16.dp
            val gap = if (layout.compact) 6.dp else 12.dp
            GlassSurface(Modifier.widthIn(max = if (layout.sideBySide) 720.dp else 560.dp).fillMaxWidth(),
                tier = GlassTier.Sheet, shape = RoundedCornerShape(24.dp),
                contentPadding = PaddingValues(padding)) {
                @Composable fun EditorContent(modifier: Modifier = Modifier) {
                    Column(modifier.fillMaxWidth().then(if (layout.scrollWholeCard) Modifier else Modifier.verticalScroll(rememberScrollState())),
                        verticalArrangement = Arrangement.spacedBy(gap)) {
                        if (layout.showHeader) Row(verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            CaptureTimestampChip(at)
                            Text("Timestamped note", style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.weight(1f).semantics { heading() })
                        }
                        BasicTextField(
                            value = value, onValueChange = onChange, singleLine = false,
                            minLines = if (layout.compact) 1 else 2, maxLines = if (layout.compact) 2 else 4,
                            textStyle = MaterialTheme.typography.bodyLarge.copy(color = scheme.onSurface),
                            cursorBrush = SolidColor(scheme.primary),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = {
                                if (value.isNotBlank()) { editorKeyboard?.hide(); onSave() }
                            }),
                            modifier = Modifier.fillMaxWidth().focusRequester(focusRequester)
                                .semantics { contentDescription = "Note at " + UiFormatters.formatDuration(at) },
                            decorationBox = { field ->
                                Box(Modifier.fillMaxWidth().clip(AppShape.radiusMd)
                                    .background(scheme.onSurface.copy(alpha = if (ClassRecorderTheme.surfaces.darkTheme) .08f else .055f))
                                    .padding(if (layout.compact) 6.dp else 12.dp)) {
                                    if (value.isEmpty()) Text(if (layout.showHeader) "Add a note…" else "Note at " + UiFormatters.formatDuration(at),
                                        style = MaterialTheme.typography.bodyLarge, color = scheme.onSurfaceVariant)
                                    field()
                                }
                            }
                        )
                    }
                }
                @Composable fun Footer(modifier: Modifier = Modifier) {
                    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DshSecondaryButton("Cancel", onClick = { editorKeyboard?.hide(); onCancel() },
                            modifier = Modifier.weight(1f), labelMaxLines = 2)
                        DshPrimaryButton("Save note", onClick = { editorKeyboard?.hide(); onSave() },
                            enabled = value.isNotBlank(), modifier = Modifier.weight(1f), labelMaxLines = 2)
                    }
                }
                when {
                    // Short/wide windows (landscape, split-screen) keep actions
                    // beside the field rather than sacrificing all edit height.
                    layout.sideBySide -> Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(gap)) {
                        EditorContent(Modifier.weight(1f))
                        Footer(Modifier.weight(1f))
                    }
                    // In an exceptionally shallow narrow viewport, one scrolling
                    // card is safer than allocating the editor zero height.
                    layout.scrollWholeCard -> Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(gap)) {
                        EditorContent()
                        Footer()
                    }
                    else -> Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(gap)) {
                        EditorContent(Modifier.weight(1f, fill = false))
                        Footer()
                    }
                }
            }
        }
    }
}

@Composable
private fun CaptureCourseSheet(
    options: List<CaptureCourseOption>, course: CourseSlot?, slot: String,
    onSelect: (CaptureCourseOption?) -> Unit, onDismiss: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    AppSheet(title = "Course for this recording", onDismiss = onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
            @Composable fun SelectionTick() {
                Icon(DshIcons.Check, contentDescription = "Selected", tint = scheme.primary, modifier = Modifier.size(20.dp))
            }
            SheetGroup {
                ListPageRow(title = "No course", modifier = Modifier.semantics { selected = course == null },
                    leading = { SettingsIcon(icon = DshIcons.Folder, tintSlot = 0) },
                    trailing = if (course == null) ({ SelectionTick() }) else null,
                    showChevron = false, onClick = { onSelect(null) })
            }
            if (options.isEmpty()) {
                Text("No timetable classes to choose from.", Modifier.padding(horizontal = 28.dp, vertical = 12.dp),
                    style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
            } else SheetGroup(title = "Timetable") {
                options.forEachIndexed { index, option ->
                    if (index > 0) ListCardDivider(startIndent = 60.dp)
                    val chosen = course == option.course && slot == option.slot
                    val metadata = listOf(option.course.room, option.course.teacher)
                        .filter(String::isNotBlank).joinToString(" · ")
                    val detail = listOf(option.whenLabel, metadata).filter(String::isNotBlank).joinToString("\n")
                    ListPageRow(title = option.course.name, subtitle = detail, subtitleMaxLines = Int.MAX_VALUE,
                        modifier = Modifier.semantics { selected = chosen },
                        leading = { SettingsIcon(icon = DshIcons.School, identityKey = option.course.name) },
                        trailing = if (chosen) ({ SelectionTick() }) else null,
                        showChevron = false, onClick = { onSelect(option) })
                }
            }
        }
    }
}

/** Prototype rsr: 64dp base strip, 18sp compact clock/28sp expanded,
 * flexible 34dp signal and fixed circular Mark/Pause actions. */
@Composable
private fun CaptureTransport(
    session: CaptureIdentity,
    elapsedSeconds: State<Long>,
    wave: CaptureSamples,
    expanded: Boolean,
    interactive: Boolean,
    onToggle: () -> Unit,
    onMark: () -> Unit,
    onPause: () -> Unit,
    onStop: (() -> Unit)?
) {
    val scheme = MaterialTheme.colorScheme
    val dsh = ClassRecorderTheme.dshColors
    val reduced = ClassRecorderTheme.reducedMotion
    val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    BoxWithConstraints(Modifier.fillMaxWidth().heightIn(min = 64.dp)
        .captureSwipe(expanded, interactive, onToggle).padding(start = 20.dp, end = 8.dp)) {
        val buttonWidth = if (onStop == null) 100.dp else 152.dp
        val maxReadout = (maxWidth - buttonWidth - 8.dp).coerceAtLeast(64.dp)
        val readoutWidth = (if (expanded) 110.dp else 92.dp) * fontScale
        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Column(Modifier.width(readoutWidth.coerceAtMost(maxReadout)).heightIn(min = 52.dp)
                .clip(AppShape.radiusSm).clickable(enabled = interactive, role = Role.Button,
                    onClickLabel = if (expanded) "Collapse recorder" else "Expand recorder", onClick = onToggle),
                verticalArrangement = Arrangement.Center) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CaptureStatusDot(if (session.paused) dsh.warning else dsh.danger,
                        pulse = interactive && !session.paused && !reduced)
                    ElapsedCaptureClock(elapsedSeconds, expanded, Modifier.weight(1f))
                }
                if (!expanded) Text(if (session.paused) "Paused" else session.course?.name ?: "No course",
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                    color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (expanded) Spacer(Modifier.weight(1f)) else {
                Box(Modifier.weight(1f).heightIn(min = 48.dp).clip(AppShape.radiusSm)
                    .clickable(enabled = interactive, role = Role.Button,
                        onClickLabel = "Expand recorder", onClick = onToggle),
                    contentAlignment = Alignment.Center) {
                    CaptureTrace(wave, if (session.paused) dsh.warning else dsh.danger,
                        Modifier.fillMaxWidth().height(34.dp).semantics {
                            contentDescription = if (session.paused) "Paused audio level" else "Live audio level"
                        }, paused = session.paused)
                }
            }
            CaptureAction(DshIcons.Bookmark, "Add timestamped note", onMark, enabled = interactive)
            CaptureAction(if (session.paused) DshIcons.PlayArrow else DshIcons.Pause,
                if (session.paused) "Resume recording" else "Pause recording", onPause, enabled = interactive)
            if (onStop != null) CaptureAction(DshIcons.Stop, "Stop and save", onStop,
                tint = dsh.onDanger, fill = dsh.danger, enabled = interactive)
        }
    }
}

@Composable
private fun CaptureStatusDot(color: Color, pulse: Boolean) {
    val opacity = if (pulse) rememberInfiniteTransition(label = "Recording pulse").animateFloat(
        initialValue = 1f, targetValue = .45f,
        animationSpec = infiniteRepeatable(tween(durationMillis = 800), RepeatMode.Reverse),
        label = "Recording dot opacity"
    ) else null
    Box(Modifier.size(9.dp).graphicsLayer { alpha = opacity?.value ?: 1f }.background(color, CircleShape))
}

@Composable
private fun CaptureAction(icon: ImageVector, label: String, click: () -> Unit,
    tint: Color = MaterialTheme.colorScheme.onSurface, fill: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    enabled: Boolean = true) {
    // The prototype's circle is 44px; reserve a 48dp touch target on Android.
    IconButton(onClick = click, enabled = enabled, modifier = Modifier.size(48.dp)) {
        Box(Modifier.size(44.dp).background(fill, CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(21.dp))
        }
    }
}

@Composable
private fun ElapsedCaptureClock(seconds: State<Long>, expanded: Boolean, modifier: Modifier = Modifier) {
    val text = UiFormatters.formatDuration(seconds.value * 1000L)
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.headlineMedium.copy(fontSize = if (expanded) 28.sp else 18.sp,
        lineHeight = if (expanded) 34.sp else 24.sp,
        fontWeight = if (expanded) FontWeight.Medium else FontWeight.SemiBold).tabular()
    BoxWithConstraints(modifier) {
        val sizing = if (text.length <= 5) "00:00" else "0".repeat(text.length - 6) + ":00:00"
        val width = measurer.measure(sizing, style = style, maxLines = 1, softWrap = false).size.width
        val scale = (with(density) { maxWidth.toPx() } / width.coerceAtLeast(1)).coerceAtMost(1f)
        Text(text, style = style.copy(fontSize = style.fontSize * scale, lineHeight = style.lineHeight * scale),
            color = MaterialTheme.colorScheme.onSurface, maxLines = 1, softWrap = false)
    }
}

internal fun ownsCaptureSession(state: RecorderState, id: String): Boolean =
    state.isRecording && state.activeRecording?.id == id

// The ring is stable. Only the draw pass observes version, not the recorder or tab layout.
internal class CaptureSamples {
    val values = FloatArray(64)
    var cursor = 0
    var count = 0
    var version by mutableIntStateOf(0)
    fun accept(state: RecorderState, id: String) {
        if (ownsCaptureSession(state, id) && !state.isPaused) add(state.amplitude)
    }

    /** The latest samples, aligned to the right and oldest first. */
    fun visibleSample(index: Int, visible: Int): Float {
        val n = minOf(visible, count)
        val sample = index - (visible - n)
        return if (sample >= 0) values[(cursor - n + sample + values.size) % values.size] else 0f
    }

    fun add(a: Float) {
        values[cursor] = if (a.isFinite()) abs(a).coerceIn(0f, 1f) else 0f
        cursor = (cursor + 1) % values.size
        count = (count + 1).coerceAtMost(values.size)
        version++
    }
}

@Composable
private fun rememberLiveSamples(state: StateFlow<RecorderState>, id: String): CaptureSamples {
    val ring = remember(id) { CaptureSamples() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(state, id, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            state.collect { s ->
                ring.accept(s, id)
            }
        }
    }
    return ring
}

// Clone the prototype's 6dp pitch, 3dp strokes and fading recency using
// actual MediaRecorder peaks. Pausing freezes the previous history, never
// synthesizing signal. Quiet ticks are only a visual zero reference.
@Composable
private fun CaptureTrace(ring: CaptureSamples, ink: Color, modifier: Modifier, paused: Boolean) {
    Canvas(modifier) {
        @Suppress("UNUSED_VARIABLE") val frame = ring.version
        if (size.width <= 0f || size.height <= 0f) return@Canvas
        val center = size.height / 2f
        val visible = (size.width / 6.dp.toPx()).toInt().coerceIn(1, ring.values.size)
        val step = size.width / visible
        for (i in 0 until visible) {
            val x = (i + .5f) * step
            val sample = ring.visibleSample(i, visible)
            val h = sqrt(sample) * center * .92f
            if (sample < .0005f || h < 1.5.dp.toPx()) {
                drawCircle(ink.copy(alpha = .22f), radius = 1.2.dp.toPx(), center = Offset(x, center))
            } else {
                val opacity = if (paused) .45f else .35f + .65f * (i + 1f) / visible
                drawLine(ink.copy(alpha = opacity), Offset(x, center - h), Offset(x, center + h),
                    strokeWidth = minOf(step * .5f, 3.dp.toPx()), cap = StrokeCap.Round)
            }
        }
    }
}
