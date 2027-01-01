package com.ryno.classrecorder.ui.screens

import android.os.SystemClock
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.util.VelocityTracker
import com.ryno.classrecorder.ui.components.MistTrack
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ryno.classrecorder.core.RecordingRecord
import com.ryno.classrecorder.core.CourseSlot
import com.ryno.classrecorder.core.PortalScheduleEndpoint
import com.ryno.classrecorder.ui.MainUiState
import com.ryno.classrecorder.ui.components.AppSheet
import com.ryno.classrecorder.ui.components.BackdropVeil
import com.ryno.classrecorder.ui.components.BindScrollUnderVeil
import com.ryno.classrecorder.ui.components.DshIcons
import com.ryno.classrecorder.ui.components.DshPrimaryButton
import com.ryno.classrecorder.ui.components.DshSecondaryButton
import com.ryno.classrecorder.ui.components.DshTextField
import com.ryno.classrecorder.ui.components.ListPageCard
import com.ryno.classrecorder.ui.components.ListPageRow
import com.ryno.classrecorder.ui.components.ListCardDivider
import com.ryno.classrecorder.ui.components.SettingsIcon
import com.ryno.classrecorder.ui.components.GlassIconButton
import com.ryno.classrecorder.ui.components.GlassSurface
import com.ryno.classrecorder.ui.components.StatusDot
import com.ryno.classrecorder.ui.components.rememberSafeSideInsets
import com.ryno.classrecorder.ui.theme.AppShape
import com.ryno.classrecorder.ui.theme.AppSpace
import com.ryno.classrecorder.ui.theme.ClassRecorderTheme
import com.ryno.classrecorder.ui.theme.DshMotion
import com.ryno.classrecorder.ui.theme.GlassTier
import com.ryno.classrecorder.ui.theme.StatusTone
import com.ryno.classrecorder.ui.theme.tabular
import kotlinx.coroutines.delay
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.time.temporal.TemporalAdjusters
import kotlin.math.roundToInt

private val SHORT_DAYS = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
private val FULL_DAYS = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")

private data class ScheduledPeriod(
    val slot: String,
    val timeRange: String,
    val course: CourseSlot,
    val isNow: Boolean,
    val isNext: Boolean,
    val manual: Boolean
) {
    val detailId = schedulePeriodKey(slot, timeRange, course)
}

/**
 * Today shows the live timetable. Recording and playback use their existing native flows.
 */
@Composable
fun ScheduleScreen(
    ui: MainUiState,
    onSyncSchedule: (String) -> Unit,
    onSignInSchedule: (String) -> Unit,
    onImportSchedule: () -> Unit,
    onRecordCourse: (CourseSlot, String) -> Unit,
    topContentInset: Dp = 0.dp,
    onScrolledUnderChange: (Float) -> Unit = {},
    onOpenSettings: (() -> Unit)? = null,
    onOpenPlayback: ((RecordingRecord) -> Unit)? = null,
    bottomContentInset: Dp = 0.dp,
    isRecording: Boolean = false,
    isActiveTab: Boolean = true,
    onManualChange: (ManualClassChange, (String?) -> Unit) -> Unit = { _, result -> result("Manual timetable editing unavailable") },
    onImportScreenshot: (() -> Unit)? = null
) {
    val haptics = LocalHapticFeedback.current
    val reduced = ClassRecorderTheme.reducedMotion
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val listState = rememberLazyListState()

    if (isActiveTab) BindScrollUnderVeil(listState = listState, onScrolledUnderChange = onScrolledUnderChange)


    var now by remember { mutableStateOf(LocalDateTime.now()) }
    val today = now.toLocalDate()
    val todayIndex = remember(today) { (today.dayOfWeek.value - 1).coerceIn(0, 6) }
    val monday = remember(today) { today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)) }
    var selectedDay by rememberSaveable { mutableIntStateOf(todayIndex) }
    var showSourceSheet by rememberSaveable { mutableStateOf(false) }
    var showManualEditor by rememberSaveable { mutableStateOf(false) }
    var manualSlot by rememberSaveable { mutableStateOf<String?>(null) }
    var manualDay by rememberSaveable { mutableIntStateOf(todayIndex) }
    fun openManualEditor(slot: String? = null) {
        manualSlot = slot
        manualDay = selectedDay
        showManualEditor = true
    }

    LaunchedEffect(isActiveTab) {
        if (!isActiveTab) return@LaunchedEffect
        while (true) {
            val refreshed = LocalDateTime.now()
            if (refreshed.toLocalDate() != now.toLocalDate() && selectedDay == now.dayOfWeek.value - 1) {
                selectedDay = refreshed.dayOfWeek.value - 1
            }
            now = refreshed
            delay(60_000L - refreshed.second * 1000L - refreshed.nano / 1_000_000L)
        }
    }

    val schedule = ui.schedule
    val dayCoursesByIndex = remember(schedule, ui.currentClass, todayIndex) {
        (0..6).map { dayIdx ->
            schedule?.slots.orEmpty().mapNotNull { row ->
                val c = row.days.getOrNull(dayIdx)
                if (c == null || c.name.isBlank()) null
                else {
                    val matchesCurrent = dayIdx == todayIndex &&
                        ui.currentClass?.weekdayIndex == dayIdx &&
                        ui.currentClass.slot == row.slot &&
                        ui.currentClass.time == row.time && ui.currentClass.course == c
                    ScheduledPeriod(
                        slot = row.slot,
                        timeRange = UiFormatters.formatTimeRange(row.time),
                        course = c,
                        isNow = matchesCurrent && ui.currentClass?.kind != "upcoming",
                        isNext = matchesCurrent && ui.currentClass?.kind == "upcoming",
                        manual = row.manual
                    )
                }
            }
        }
    }

    val selectedPeriods = dayCoursesByIndex.getOrElse(selectedDay) { emptyList() }
    val nowMinutes = now.hour * 60 + now.minute
    val dayProgress = remember(selectedDay, todayIndex, selectedPeriods, nowMinutes) {
        if (selectedDay == todayIndex) scheduleDayProgress(selectedPeriods.map { it.timeRange }, nowMinutes)
        else null
    }
    val ranges = selectedPeriods.map { it.timeRange }
    val order = remember(selectedPeriods) { agendaOrder(ranges) }
    val activeIndex = if (selectedDay == todayIndex) agendaActiveIndex(ranges, nowMinutes) else null
    val nextIndex = if (selectedDay == todayIndex && activeIndex == null) {
        dayProgress?.nextIndex ?: if (dayProgress == null) selectedPeriods.indices.firstOrNull { index ->
            val period = selectedPeriods[index]
            val start = scheduleMinutes(period.timeRange.substringBefore('–'))
            val end = scheduleMinutes(period.timeRange.substringAfter('–', ""))
            period.isNext && start != null && end != null && end > start && start - nowMinutes in 1..15
        } else null
    } else null
    val selectedDate = monday.plusDays(selectedDay.toLong())
    var detailKey by rememberSaveable(selectedDate.toEpochDay()) { mutableStateOf<String?>(null) }
    val detailPeriod = selectedPeriods.firstOrNull { detailKey == it.detailId }
    LaunchedEffect(isActiveTab) {
        if (!isActiveTab) { detailKey = null; showSourceSheet = false; showManualEditor = false }
    }
    val latestRecordings = remember(ui.recordings, selectedDate) {
        scheduleRecordingsOn(ui.recordings, selectedDate)
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val (startInset, endInset) = rememberSafeSideInsets(maxWidth)

        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 20.dp + startInset,
                end = 20.dp + endInset,
                top = topContentInset + 8.dp,
                bottom = if (bottomContentInset > 0.dp) bottomContentInset + 14.dp else navBottom + 44.dp
            ),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item(key = "schedule_header") {
                ScheduleHeaderBar(
                    date = selectedDate,
                    isToday = selectedDay == todayIndex,
                    onJumpToday = { selectedDay = todayIndex },
                    onOpenSource = { showSourceSheet = true },
                    onOpenSettings = onOpenSettings
                )
            }

            item(key = "week_strip") {
                WeekStripCard(monday, todayIndex, selectedDay, dayCoursesByIndex) { idx ->
                    if (idx != selectedDay) {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        selectedDay = idx
                    }
                }
            }

            when {
                schedule == null -> {
                    item(key = "empty_no_schedule") {
                        ScheduleEmptyState(day = FULL_DAYS[selectedDay], hasTimetable = false,
                            enabled = !ui.isSyncing, onAdd = { openManualEditor() }, onImport = { showSourceSheet = true })
                    }
                }
                selectedPeriods.isEmpty() -> {
                    item(key = "empty_day_$selectedDay") {
                        ScheduleEmptyState(day = FULL_DAYS[selectedDay], hasTimetable = true,
                            enabled = !ui.isSyncing, onAdd = { openManualEditor() }, onImport = { showSourceSheet = true })
                    }
                }
                else -> {
                    val finished = dayProgress?.let { it.total == it.completed } == true
                    if (dayProgress != null && selectedDay == todayIndex && activeIndex == null &&
                        (finished || (dayProgress.minutesUntilNext ?: 0) > 15)) {
                        item(key = "today_quiet_summary") {
                            ScheduleQuietSummary(finished)
                        }
                    }
                    items(
                        items = order,
                        key = { sourceIndex -> "${selectedDay}_${sourceIndex}_${selectedPeriods[sourceIndex].detailId}" }
                    ) { sourceIndex ->
                        val period = selectedPeriods[sourceIndex]
                        val start = scheduleMinutes(period.timeRange.substringBefore('–'))
                        val end = scheduleMinutes(period.timeRange.substringAfter('–', ""))
                        val active = sourceIndex == activeIndex
                        val next = sourceIndex == nextIndex
                        PeriodClassCard(
                            period = period, active = active, next = next,
                            past = selectedDate < today || (selectedDate == today && end != null && end <= nowMinutes),
                            remaining = when {
                                active && end != null -> end - nowMinutes
                                next && start != null -> start - nowMinutes
                                else -> null
                            },
                            activeProgress = if (active && start != null && end != null && end > start)
                                ((nowMinutes - start).toFloat() / (end - start)).coerceIn(0f, 1f) else null,
                            canRecord = !isRecording && ((period.isNow && active) ||
                                (period.isNext && next && start != null && start - nowMinutes in 1..15)),
                            recording = latestRecordings[period.course.name to period.slot],
                            onOpenPlayback = onOpenPlayback, onDetails = { detailKey = period.detailId },
                            onEdit = if (period.manual && !ui.isSyncing) {
                                { openManualEditor(period.slot) }
                            } else null,
                            onRecord = { onRecordCourse(period.course, period.slot) }
                        )
                    }
                    // Manual management stays in the agenda, without breaking the
                    // original continuous time rail with an unrelated count toolbar.
                    item(key = "add_manual_class") {
                        TimetableAddClassAction(
                            modifier = Modifier.padding(start = agendaRailWidth() + 8.dp),
                            enabled = !ui.isSyncing, onClick = { openManualEditor() })
                    }
                }
            }
        }

        BackdropVeil(
            fromTop = false,
            solidHeight = navBottom + 88.dp,
            feather = 40.dp.coerceAtMost(maxHeight / 5),
            alpha = 1f,
            modifier = Modifier.align(Alignment.BottomCenter)
        )
    }

    if (isActiveTab && detailPeriod != null) {
        val courseClips = remember(ui.recordings, detailPeriod.course.name) {
            ui.recordings.filter { it.courseName == detailPeriod.course.name && it.status == "completed" }
                .sortedByDescending { UiFormatters.normalizeEpochMillis(it.startedAt) }.take(3)
        }
        ScheduleClassSheet(detailPeriod, selectedDate, courseClips, isRecording, onOpenPlayback,
            onRecord = { onRecordCourse(detailPeriod.course, detailPeriod.slot) },
            onEdit = if (detailPeriod.manual) {
                { detailKey = null; openManualEditor(detailPeriod.slot) }
            } else null,
            onDismiss = { detailKey = null })
    }

    if (isActiveTab && showManualEditor) {
        val row = schedule?.slots?.firstOrNull { it.manual && it.slot == manualSlot }
        ManualClassEditor(
            slot = manualSlot, day = manualDay, row = row, busy = ui.isSyncing,
            scheduleSlots = schedule?.slots.orEmpty(),
            today = todayIndex, nowMinutes = now.hour * 60 + now.minute,
            onChange = { change, done ->
                onManualChange(change) { error ->
                    if (error == null && !change.delete) selectedDay = change.day
                    done(error)
                }
            },
            onDismiss = { showManualEditor = false }
        )
    }

    if (isActiveTab && showSourceSheet) {
        ScheduleSourceSheet(
            initialUrl = ui.scheduleSourceInput,
            school = schedule?.schoolName,
            isSyncing = ui.isSyncing,
            onRefresh = schedule?.sourceUrl?.takeIf(String::isNotBlank)?.let { url ->
                { onSyncSchedule(url); showSourceSheet = false }
            },
            onSync = { url ->
                onSyncSchedule(url)
                showSourceSheet = false
            },
            onSignIn = { url ->
                showSourceSheet = false
                onSignInSchedule(url)
            },
            onImport = {
                showSourceSheet = false
                onImportSchedule()
            },
            onImportScreenshot = onImportScreenshot?.let { launch ->
                { showSourceSheet = false; launch() }
            },
            onDismiss = { showSourceSheet = false }
        )
    }
}

@Composable
private fun ScheduleHeaderBar(
    date: LocalDate,
    isToday: Boolean,
    onJumpToday: () -> Unit,
    onOpenSource: () -> Unit,
    onOpenSettings: (() -> Unit)?
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val fontScale = LocalDensity.current.fontScale
        val compact = maxWidth / fontScale < 310.dp
        val title = if (isToday) "Today" else (if (compact) SHORT_DAYS else FULL_DAYS)[date.dayOfWeek.value - 1]
        val dateLine = remember(date, isToday, compact) {
            val pattern = if (isToday) { if (compact) "EEE, MMM d" else "EEEE, MMMM d" }
                else { if (compact) "MMM d" else "MMMM d" }
            date.format(DateTimeFormatter.ofPattern(pattern, Locale.ENGLISH))
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.headlineLarge.copy(fontSize = 28.sp, lineHeight = 34.sp),
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.semantics { heading() })
                Text(dateLine, style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (!isToday) GlassIconButton(DshIcons.EventAvailable, "Back to today", onJumpToday, visualSize = 44.dp, iconTint = MaterialTheme.colorScheme.onSurface)
            GlassIconButton(DshIcons.CalendarMonth, "Timetable source and sync", onOpenSource, visualSize = 44.dp, iconTint = MaterialTheme.colorScheme.onSurface)
            if (onOpenSettings != null) GlassIconButton(DshIcons.Settings, "Settings", onOpenSettings, visualSize = 44.dp, iconTint = MaterialTheme.colorScheme.onSurface)
        }
    }
}

/**
 * Only completed horizontal drags change the selected day; a vertical gesture
 * can scroll the timetable, and accessibility/keyboard clicks use the same tabs.
 */
@Composable
private fun WeekStripCard(
    monday: LocalDate,
    todayIndex: Int,
    selectedDay: Int,
    dayCoursesByIndex: List<List<ScheduledPeriod>>,
    onSelectDay: (Int) -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val colors = ClassRecorderTheme.dshColors
    val dark = ClassRecorderTheme.surfaces.darkTheme
    val density = LocalDensity.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val select by rememberUpdatedState(onSelectDay)
    var dragged by remember { mutableStateOf<Float?>(null) }
    val reduced = ClassRecorderTheme.reducedMotion
    val currentDay by rememberUpdatedState(selectedDay)
    val held by animateFloatAsState(
        if (dragged != null && !reduced) 1f else 0f,
        animationSpec = DshMotion.thumbSpring(reduced), label = "weekGrab"
    )
    val settled by animateFloatAsState(
        targetValue = dragged ?: selectedDay.toFloat(),
        animationSpec = if (dragged != null) snap() else DshMotion.thumbSpring(ClassRecorderTheme.reducedMotion),
        label = "weekThumb"
    )
    val active = dragged?.roundToInt() ?: selectedDay
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val step = maxWidth / 7
        val stepPx = with(density) { step.toPx() }.coerceAtLeast(1f)
        val stripHeight = with(density) { (70.dp * fontScale.coerceAtLeast(1f)) }
        Box(
            Modifier.fillMaxWidth().height(stripHeight)
                .pointerInput(rtl, stepPx) {
                    val velocity = VelocityTracker()
                    var lastMove = 0L
                    try {
                        detectHorizontalDragGestures(
                            onDragStart = {
                                velocity.resetTracking()
                                lastMove = 0L
                                dragged = MistTrack.start(it.x, size.width.toFloat(), 0f, stepPx, currentDay, 6, rtl)
                            },
                            onDragEnd = {
                                dragged?.let {
                                    select(MistTrack.release(it, velocity.calculateVelocity().x,
                                        SystemClock.uptimeMillis() - lastMove, stepPx, 6, rtl))
                                }
                                dragged = null
                            },
                            onDragCancel = { dragged = null }
                        ) { change, dx ->
                            velocity.addPosition(change.uptimeMillis, change.position)
                            lastMove = change.uptimeMillis
                            dragged = MistTrack.move(dragged ?: currentDay.toFloat(), dx, stepPx, 6, rtl)
                            change.consume()
                        }
                    } finally {
                        dragged = null
                    }
                }
        ) {
            Box(Modifier.offset { IntOffset(((dragged ?: settled) * stepPx).roundToInt(), 0) }
                .width(step).fillMaxHeight().padding(horizontal = 1.dp)
                .graphicsLayer {
                    scaleX = 1f + (.13f * held)
                    scaleY = 1f + (.04f * held)
                }
                .clip(AppShape.radiusMd).background(scheme.onSurface))
            Row(Modifier.fillMaxSize().selectableGroup()) {
                SHORT_DAYS.forEachIndexed { i, label ->
                    val selected = active == i
                    val isToday = i == todayIndex
                    val date = monday.plusDays(i.toLong())
                    val classes = dayCoursesByIndex[i]
                    val names = remember(classes) { classes.map { it.course.name }.distinct().take(4) }
                    val ink by animateColorAsState(
                        if (selected) scheme.surface else if (isToday) scheme.primary else scheme.onSurface,
                        animationSpec = DshMotion.quickTween(reduced),
                        label = "dateInk"
                    )
                    Column(Modifier.weight(1f).fillMaxHeight().clip(AppShape.radiusMd)
                        .semantics(mergeDescendants = true) {
                            contentDescription = "${FULL_DAYS[i]}, ${date.monthValue}/${date.dayOfMonth}" +
                                (if (isToday) ", today" else "") + ", ${classes.size} " +
                                (if (classes.size == 1) "class" else "classes")
                        }
                        .selectable(selected = i == selectedDay, role = Role.Tab, onClick = { select(i) }),
                        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(label, maxLines = 1, softWrap = false,
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, lineHeight = 17.sp),
                            color = if (selected) scheme.surface.copy(alpha = 0.78f) else scheme.onSurfaceVariant)
                        Text(date.dayOfMonth.toString(), maxLines = 1, softWrap = false,
                            style = MaterialTheme.typography.titleLarge.copy(lineHeight = 24.sp).tabular(), color = ink)
                        Row(Modifier.height(8.dp), verticalAlignment = Alignment.Bottom,
                            horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                            names.forEach { name ->
                                Box(Modifier.size(5.dp).clip(CircleShape)
                                    .background(if (selected) scheme.surface.copy(alpha = 0.82f) else colors.courseDot(name, dark)))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ScheduleEmptyState(day: String, hasTimetable: Boolean, enabled: Boolean,
    onAdd: () -> Unit, onImport: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    GlassSurface(Modifier.fillMaxWidth(), contentPadding = PaddingValues(16.dp)) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.size(40.dp).clip(AppShape.radiusMd).background(scheme.primaryContainer),
                    contentAlignment = Alignment.Center) {
                    Icon(if (hasTimetable) DshIcons.EventAvailable else DshIcons.CalendarMonth,
                        contentDescription = null, tint = scheme.onPrimaryContainer, modifier = Modifier.size(22.dp))
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(if (hasTimetable) "No classes scheduled" else "Your timetable is empty",
                        style = MaterialTheme.typography.titleMedium, color = scheme.onSurface,
                        modifier = Modifier.semantics { heading() })
                    if (!hasTimetable) Text("Start with a class on $day, or import your timetable.",
                        style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
                }
            }
            if (!hasTimetable) {
                // Claude's empty timetable gives import the one primary action.
                DshPrimaryButton("Import timetable", onClick = onImport, enabled = enabled,
                    modifier = Modifier.fillMaxWidth(), labelMaxLines = 2)
            }
            TimetableAddClassAction(enabled = enabled, onClick = onAdd)
        }
    }
}

/**
 * The original Mist Cards prototype keeps a single timeline: a quiet, outside
 * time rail, compact course rows, and one larger live/upcoming class card.
 */
@Composable
private fun ScheduleQuietSummary(finished: Boolean) {
    val scheme = MaterialTheme.colorScheme
    GlassSurface(Modifier.fillMaxWidth(), shape = AppShape.radiusLg) {
        Column(Modifier.fillMaxWidth()
            .background(Color.White.copy(alpha = if (ClassRecorderTheme.surfaces.darkTheme) 0.05f else 0.70f))
            .padding(18.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(if (finished) "Classes are over for today" else "Free right now",
                style = MaterialTheme.typography.titleLarge, color = scheme.onSurface,
                modifier = Modifier.semantics { heading() })
            Text("You can still record a study group or a talk.",
                style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun PeriodClassCard(
    period: ScheduledPeriod,
    active: Boolean,
    next: Boolean,
    past: Boolean,
    remaining: Int?,
    activeProgress: Float?,
    canRecord: Boolean,
    recording: RecordingRecord?,
    onOpenPlayback: ((RecordingRecord) -> Unit)?,
    onDetails: () -> Unit,
    onEdit: (() -> Unit)?,
    onRecord: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val name = period.course.name
    val (tile, tileInk) = ClassRecorderTheme.dshColors.identityPair(name)
    val clockStart = period.timeRange.substringBefore('–').ifBlank { "—" }
    val clockEnd = period.timeRange.substringAfter('–', "")
    val fontScale = LocalDensity.current.fontScale
    val rail = agendaRailWidth()
    val upcoming = next && remaining != null && remaining in 1..15
    val featured = active || upcoming
    val hasRecording = recording != null && onOpenPlayback != null
    val roomTeacher = listOf(
        period.course.room,
        period.course.teacher.takeUnless { hasRecording && !featured }.orEmpty()
    ).filter(String::isNotBlank).joinToString(" · ")
    val dark = ClassRecorderTheme.surfaces.darkTheme
    val insetFill = scheduleInsetFill()
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top) {
        Column(Modifier.width(rail).padding(top = 14.dp), verticalArrangement = Arrangement.spacedBy(0.dp)) {
            Text(clockStart, style = MaterialTheme.typography.labelLarge.copy(lineHeight = 19.sp).tabular(),
                color = if (past) scheme.onSurfaceVariant else scheme.onSurface, maxLines = 1)
            if (clockEnd.isNotBlank()) Text(clockEnd,
                style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 19.sp).tabular(),
                color = scheme.onSurfaceVariant, maxLines = 1)
        }
        GlassSurface(Modifier.weight(1f), tier = GlassTier.Card, shape = AppShape.radiusLg) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val compact = maxWidth / fontScale < 212.dp
                // Match compact original rows only while the actual title remains legible.
                // A long Latin course + manual Edit + duration can otherwise collapse the
                // identity into three single-word lines at an ordinary phone width.
                val density = LocalDensity.current
                val measurer = rememberTextMeasurer()
                val titleStyle = MaterialTheme.typography.titleMedium.copy(lineHeight = 22.sp)
                val durationStyle = MaterialTheme.typography.labelLarge.tabular()
                val playText = recording?.let { UiFormatters.formatDuration(it.durationMs) }.orEmpty()
                val inlinePlay = !featured && hasRecording && !compact && run {
                    val durationPx = measurer.measure(AnnotatedString(playText), style = durationStyle,
                        maxLines = 1, softWrap = false).size.width
                    val available = with(density) {
                        // left pad + identity tile + gap + end pad + play chrome + right pad + optional Edit.
                        (maxWidth - 12.dp - 40.dp - 12.dp - 4.dp - 40.dp - 10.dp -
                            if (onEdit != null) 48.dp else 0.dp).roundToPx() - durationPx
                    }.coerceAtLeast(0)
                    available > 0 && !measurer.measure(AnnotatedString(name), style = titleStyle,
                        maxLines = 2, constraints = Constraints(maxWidth = available)).hasVisualOverflow
                }
                val pad = if (compact) 10.dp else if (featured) 18.dp else 16.dp
                val iconSize = if (featured && !compact) 52.dp else if (compact) 32.dp else 40.dp
                val actionPadding = if (compact) 10.dp else 12.dp
                Column(Modifier.fillMaxWidth()
                    .then(if (featured) Modifier.background(Color.White.copy(alpha = if (dark) 0.05f else 0.70f)) else Modifier)) {
                    Row(Modifier.fillMaxWidth().padding(end = if (inlinePlay) 10.dp else 0.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Row(
                            Modifier.weight(1f)
                                .clickable(role = Role.Button, onClickLabel = "Class details", onClick = onDetails)
                                .heightIn(min = if (featured) 80.dp else 64.dp)
                                .padding(start = if (featured) pad else if (compact) 10.dp else 12.dp,
                                    end = if (inlinePlay || (onEdit != null && !compact)) 4.dp else pad,
                                    top = if (featured) 18.dp else 10.dp,
                                    bottom = if (featured) 12.dp else 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(if (compact) 8.dp else if (featured) 14.dp else 12.dp)
                        ) {
                            Box(Modifier.size(iconSize)
                                .clip(if (featured && !compact) AppShape.radiusMd else AppShape.radiusSm)
                                .background(tile), contentAlignment = Alignment.Center) {
                                Text(scheduleInitial(name), style = if (featured && !compact)
                                    MaterialTheme.typography.headlineSmall.copy(fontSize = 23.sp, lineHeight = 28.sp)
                                    else MaterialTheme.typography.titleLarge,
                                    maxLines = 1, overflow = TextOverflow.Clip, color = tileInk)
                            }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(0.dp)) {
                                Text(name, style = if (featured) MaterialTheme.typography.headlineSmall.copy(
                                    fontSize = if (compact) 18.sp else 22.sp,
                                    lineHeight = if (compact) 24.sp else 28.sp)
                                    else MaterialTheme.typography.titleMedium.copy(lineHeight = 22.sp),
                                    color = if (past) scheme.onSurfaceVariant else scheme.onSurface,
                                    maxLines = if (featured) 3 else 2, overflow = TextOverflow.Ellipsis)
                                if (roomTeacher.isNotBlank()) Text(roomTeacher,
                                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = if (featured) 15.sp else 14.sp,
                                        lineHeight = 20.sp), color = scheme.onSurfaceVariant,
                                    maxLines = if (featured || compact) 2 else 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (!featured && !hasRecording && (onEdit == null || compact)) {
                                Icon(DshIcons.ChevronRight, null, tint = scheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp))
                            }
                        }
                        if (onEdit != null && !compact) {
                            // Native-only management affordance retained; use a quiet
                            // in-card target rather than a second floating chrome.
                            GlassIconButton(DshIcons.EditNote, "Edit $name at $clockStart", onEdit,
                                visualSize = 32.dp, iconSize = 18.dp, tier = GlassTier.Pill,
                                iconTint = scheme.onSurfaceVariant)
                        }
                        if (inlinePlay && recording != null && onOpenPlayback != null) {
                            Row(Modifier.clip(AppShape.radiusSm).background(insetFill)
                                .semantics(mergeDescendants = true) {
                                    contentDescription = "Play recording · ${UiFormatters.formatDuration(recording.durationMs)}"
                                }
                                .clickable(role = Role.Button, onClickLabel = "Play recording",
                                    onClick = { onOpenPlayback(recording) })
                                .heightIn(min = 48.dp).padding(horizontal = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                Icon(DshIcons.PlayArrow, null, tint = scheme.primary, modifier = Modifier.size(18.dp))
                                Text(UiFormatters.formatDuration(recording.durationMs),
                                    style = MaterialTheme.typography.labelLarge.tabular(), color = scheme.onSurface,
                                    maxLines = 1, softWrap = false)
                            }
                        }
                    }
                    if (featured) {
                        Column(Modifier.fillMaxWidth().padding(start = pad, end = pad, bottom = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (activeProgress != null) {
                                // The prototype uses one substantial (6dp) progress
                                // bar and the live state immediately below it.
                                Spacer(Modifier.height(6.dp))
                                Box(Modifier.fillMaxWidth().height(6.dp).clip(CircleShape).background(insetFill.copy(alpha = if (dark) 0.16f else 0.12f))) {
                                    Box(Modifier.fillMaxWidth(activeProgress).fillMaxHeight().clip(CircleShape).background(scheme.primary))
                                }
                            }
                            if (compact) {
                                Text(if (active) "In class now" else "Starts in ${remaining ?: 0} min",
                                    style = MaterialTheme.typography.labelLarge, color = scheme.onSurface)
                                if (active && remaining != null) Text("${remaining.coerceAtLeast(0)} min left",
                                    style = MaterialTheme.typography.bodyMedium.tabular(), color = scheme.onSurfaceVariant)
                                else if (!active && clockEnd.isNotBlank()) Text("Ends $clockEnd",
                                    style = MaterialTheme.typography.bodyMedium.tabular(), color = scheme.onSurfaceVariant)
                            } else {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically) {
                                    Text(if (active) "In class now" else "Starts in ${remaining ?: 0} min",
                                        style = MaterialTheme.typography.labelLarge, color = scheme.onSurface)
                                    if (active && remaining != null) Text("${remaining.coerceAtLeast(0)} min left",
                                        style = MaterialTheme.typography.bodyMedium.tabular(), color = scheme.onSurfaceVariant)
                                    else if (!active && clockEnd.isNotBlank()) Text("Ends $clockEnd",
                                        style = MaterialTheme.typography.bodyMedium.tabular(), color = scheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                    if (hasRecording && !inlinePlay || canRecord || (onEdit != null && compact)) {
                        Column(Modifier.fillMaxWidth().padding(start = actionPadding, end = actionPadding, bottom = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (hasRecording && !inlinePlay && recording != null && onOpenPlayback != null) {
                                TimetableInsetAction("Play recording · ${UiFormatters.formatDuration(recording.durationMs)}",
                                    icon = DshIcons.PlayArrow, onClick = { onOpenPlayback(recording) })
                            }
                            if (canRecord) {
                                // This action really starts a recording in native,
                                // so retain the explicit label, not the prototype's
                                // different course-selection-only "Save to" label.
                                TimetableInsetAction("Record this class", icon = DshIcons.Mic, onClick = onRecord)
                            }
                            if (onEdit != null && compact) {
                                TimetableInsetAction("Edit class", icon = DshIcons.EditNote, onClick = onEdit)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun scheduleInsetFill(): Color {
    val scheme = MaterialTheme.colorScheme
    return scheme.onSurface.copy(alpha = if (ClassRecorderTheme.surfaces.darkTheme) 0.08f else 0.065f)
}

@Composable
private fun agendaRailWidth() = 48.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.65f)

/**
 * Add class is a standalone destination, not a selected value inside an
 * existing course. Match the resting glass tier/edge of neighboring cards.
 */
@Composable
internal fun TimetableAddClassAction(
    modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val ink = if (enabled) scheme.onSurface else ClassRecorderTheme.dshColors.textDisabled
    GlassSurface(modifier.fillMaxWidth(), tier = GlassTier.Card, shape = AppShape.radiusLg,
        enabled = enabled, onClick = onClick) {
        TimetableActionRow("Add class", DshIcons.Add, DshIcons.ChevronRight,
            enabled = enabled, ink = ink, trailingTint = if (enabled) scheme.onSurfaceVariant else ink,
            modifier = Modifier.fillMaxWidth())
    }
}

/** Native timetable actions inside a card use the prototype's inset selector vocabulary. */
@Composable
internal fun TimetableInsetAction(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector,
    modifier: Modifier = Modifier, enabled: Boolean = true, filterSelected: Boolean? = null,
    trailingIcon: androidx.compose.ui.graphics.vector.ImageVector = DshIcons.ChevronRight,
    onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val ink = when {
        !enabled -> ClassRecorderTheme.dshColors.textDisabled
        filterSelected == true -> scheme.surface
        else -> scheme.onSurface
    }
    val rowFill = if (filterSelected == true) scheme.onSurface else scheduleInsetFill()
    TimetableActionRow(label, icon, trailingIcon, enabled, ink,
        trailingTint = if (enabled && filterSelected != true) scheme.onSurfaceVariant else ink,
        modifier = modifier.fillMaxWidth().clip(AppShape.radiusMd).background(rowFill)
            .then(if (filterSelected != null) Modifier.semantics { selected = filterSelected } else Modifier)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick))
}

@Composable
private fun TimetableActionRow(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector,
    trailingIcon: androidx.compose.ui.graphics.vector.ImageVector, enabled: Boolean,
    ink: Color, trailingTint: Color, modifier: Modifier) {
    val scheme = MaterialTheme.colorScheme
    Row(modifier.heightIn(min = 52.dp)
        .padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.size(32.dp).clip(AppShape.radiusSm).background(scheme.primaryContainer),
            contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = if (enabled) scheme.onPrimaryContainer else ink, modifier = Modifier.size(18.dp))
        }
        Text(label, style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp, lineHeight = 20.sp),
            color = ink, modifier = Modifier.weight(1f))
        Icon(trailingIcon, null, tint = trailingTint, modifier = Modifier.size(20.dp))
    }
}

/** Class details remain useful for unrecorded, past, and future periods. */
@Composable
private fun ScheduleClassSheet(
    period: ScheduledPeriod,
    date: LocalDate,
    clips: List<RecordingRecord>,
    isRecording: Boolean,
    onOpenPlayback: ((RecordingRecord) -> Unit)?,
    onRecord: () -> Unit,
    onEdit: (() -> Unit)?,
    onDismiss: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    AppSheet(onDismiss = onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = AppSpace.sheetGutter),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // Original class sheet leads with the actual course identity, not a generic duplicate title.
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                MistCourseBadge(period.course.name, large = true)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(period.course.name, style = MaterialTheme.typography.headlineSmall,
                        modifier = Modifier.semantics { heading() })
                    Text(listOf(FULL_DAYS[date.dayOfWeek.value - 1], period.timeRange,
                        if (period.manual) "Added manually" else "Period ${period.slot}").filter(String::isNotBlank).joinToString(" · "),
                        style = MaterialTheme.typography.bodyMedium.tabular(), color = scheme.onSurfaceVariant)
                    if (period.course.room.isNotBlank() || period.course.teacher.isNotBlank())
                        Text(listOf(period.course.room, period.course.teacher).filter(String::isNotBlank).joinToString(" · "),
                            style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
                }
            }
            if (!isRecording) DshPrimaryButton(label = "Record this class", icon = DshIcons.Mic, danger = true,
                minHeight = 52.dp, labelMaxLines = 2, modifier = Modifier.fillMaxWidth(), onClick = { onDismiss(); onRecord() })
            if (onEdit != null) DshSecondaryButton(label = "Edit class", icon = DshIcons.EditNote,
                modifier = Modifier.fillMaxWidth(), onClick = onEdit)
            Text("Recent recordings", style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() })
            if (clips.isEmpty()) {
                Text("None yet for this course.", style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
            } else {
                clips.forEach { clip ->
                    GlassSurface(modifier = Modifier.fillMaxWidth(), shape = AppShape.radiusMd,
                        onClick = onOpenPlayback?.let { open -> { onDismiss(); open(clip) } },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
                        Row(Modifier.heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(UiFormatters.formatTimestamp(clip.startedAt), style = MaterialTheme.typography.bodyMedium.tabular(),
                                modifier = Modifier.weight(1f))
                            Text(UiFormatters.formatDuration(clip.durationMs), style = MaterialTheme.typography.labelLarge.tabular(),
                                color = scheme.onSurfaceVariant)
                            if (onOpenPlayback != null) Icon(DshIcons.PlayArrow, contentDescription = "Play recording",
                                modifier = Modifier.padding(start = 6.dp).size(18.dp), tint = scheme.primary)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ScheduleSourceSheet(
    initialUrl: String,
    school: String?,
    isSyncing: Boolean,
    onRefresh: (() -> Unit)?,
    onSync: (String) -> Unit,
    onSignIn: (String) -> Unit,
    onImport: () -> Unit,
    onImportScreenshot: (() -> Unit)?,
    onDismiss: () -> Unit
) {
    // Do not silently submit the truncated prefix of an oversized pasted URL.
    val maxSourceChars = 4096
    var sourceTooLong by remember(initialUrl) { mutableStateOf(initialUrl.length > maxSourceChars) }
    var input by remember(initialUrl) { mutableStateOf(initialUrl.take(maxSourceChars)) }
    val portalEndpoint = remember(input, sourceTooLong) { if (sourceTooLong) null else PortalScheduleEndpoint.parse(input) }
    val dsh = ClassRecorderTheme.dshColors

    AppSheet(
        onDismiss = onDismiss,
        title = "Timetable source"
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = AppSpace.sheetGutter),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (!school.isNullOrBlank() || onRefresh != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(school?.takeIf(String::isNotBlank) ?: "Current timetable",
                        style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    if (onRefresh != null) GlassIconButton(
                        icon = DshIcons.Refresh,
                        contentDescription = if (isSyncing) "Syncing timetable…" else "Sync timetable",
                        enabled = !isSyncing,
                        onClick = onRefresh
                    )
                }
            }
            Text(
                text = "Paste your NUTC ePortal address or a uni-campus share link. Syncing or importing replaces all existing classes; recordings and notes are kept.",
                style = MaterialTheme.typography.bodySmall,
                color = dsh.textTertiary
            )

            DshTextField(
                value = input,
                onValueChange = { sourceTooLong = it.length > maxSourceChars; input = it.take(maxSourceChars) },
                label = "Portal address or share link",
                placeholder = "https://portal.example.com or share code",
                mono = true,
                imeAction = ImeAction.Go,
                onImeAction = {
                    if (!sourceTooLong && input.isNotBlank() && !isSyncing) {
                        if (portalEndpoint != null) onSignIn(portalEndpoint.url)
                        else onSync(input.trim())
                    }
                }
            )

            if (input.isNotBlank()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    StatusDot(
                        tone = if (portalEndpoint != null) StatusTone.Ok else StatusTone.Idle,
                        size = 7.dp
                    )
                    Text(
                        text = if (sourceTooLong) {
                            "Address is too long (max 4,096 characters)"
                        } else if (portalEndpoint != null) {
                            "NUTC ePortal · ${portalEndpoint.host} (may ask you to sign in)"
                        } else {
                            "uni-campus share link or code"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = dsh.textTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(Modifier.height(2.dp))

            if (portalEndpoint != null) {
                DshPrimaryButton(
                    label = if (isSyncing) "Syncing…" else "Sign in & sync",
                    enabled = !isSyncing,
                    onClick = { onSignIn(portalEndpoint.url) },
                    modifier = Modifier.fillMaxWidth()
                )
            } else {
                DshPrimaryButton(
                    label = if (isSyncing) "Syncing…" else "Sync timetable",
                    enabled = !sourceTooLong && input.isNotBlank() && !isSyncing,
                    onClick = { onSync(input.trim()) },
                    modifier = Modifier.fillMaxWidth()
                )
            }
            // Alternate sources are destinations, not three competing CTAs.
            ListPageCard(modifier = if (isSyncing) Modifier.semantics { disabled() } else Modifier) {
                if (portalEndpoint != null) {
                    ListPageRow(title = "Sync now", leading = { SettingsIcon(DshIcons.Refresh) },
                        onClick = if (!isSyncing) ({ onSync(portalEndpoint.url) }) else null)
                    ListCardDivider(startIndent = 70.dp)
                }
                ListPageRow(title = "Import timetable file", leading = { SettingsIcon(DshIcons.File) },
                    onClick = onImport.takeUnless { isSyncing })
                if (onImportScreenshot != null) {
                    ListCardDivider(startIndent = 70.dp)
                    ListPageRow(title = "Import UniGent screenshot", leading = { SettingsIcon(DshIcons.Image) },
                        onClick = onImportScreenshot.takeUnless { isSyncing })
                }
            }
        }
    }
}
