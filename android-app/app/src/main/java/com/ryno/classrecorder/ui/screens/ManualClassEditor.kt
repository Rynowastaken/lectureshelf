package com.ryno.classrecorder.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TimePickerLayoutType
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.ryno.classrecorder.ui.components.GlassSurface
import com.ryno.classrecorder.ui.components.ListPageCard
import com.ryno.classrecorder.ui.components.ListPageRow
import com.ryno.classrecorder.ui.theme.AppShape
import com.ryno.classrecorder.ui.theme.tabular
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.ryno.classrecorder.core.TimeSlotRow
import com.ryno.classrecorder.ui.components.AppSheet
import com.ryno.classrecorder.ui.components.DshIcons
import com.ryno.classrecorder.ui.components.DshPrimaryButton
import com.ryno.classrecorder.ui.components.DshSecondaryButton
import com.ryno.classrecorder.ui.components.DshTextField
import com.ryno.classrecorder.ui.theme.AppSpace
import org.json.JSONObject

data class ManualClassChange(
    val slot: String? = null,
    val delete: Boolean = false,
    val day: Int = 0,
    val start: String = "",
    val end: String = "",
    val name: String = "",
    val teacher: String = "",
    val room: String = ""
) {
    fun validationError(): String? {
        if (delete) return if (slot.isNullOrBlank()) "Choose a manually added class." else null
        if (day !in 0..6) return "Choose a weekday"
        if (name.isBlank()) return "Enter a course name"
        if (listOf(name, teacher, room).any { it.length > 256 || it.any(Char::isISOControl) }) {
            return "Use up to 256 characters per field, without line breaks or unsupported characters."
        }
        val from = manualClock(start) ?: return "Enter a start time (e.g., 09:00)"
        val to = manualClock(end) ?: return "Enter an end time (e.g., 10:30)"
        if (from >= to) return "End time must be later than start time"
        return null
    }

    fun toJson(): String = JSONObject().apply {
        put("slot", slot ?: JSONObject.NULL)
        put("delete", delete)
        put("weekdayIndex", day)
        put("start", start.trim())
        put("end", end.trim())
        put("name", name.trim())
        put("teacher", teacher.trim())
        put("room", room.trim())
    }.toString()
}

private fun manualClock(value: String): Int? {
    val clock = value.trim()
    if (!Regex("[0-9]{1,2}:[0-9]{2}").matches(clock)) return null
    return scheduleMinutes(clock)
}

private val MANUAL_DAY_NAMES = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")

@Composable
internal fun ManualClassEditor(
    slot: String?,
    day: Int,
    row: TimeSlotRow?,
    busy: Boolean,
    scheduleSlots: List<TimeSlotRow>,
    today: Int,
    nowMinutes: Int,
    onChange: (ManualClassChange, (String?) -> Unit) -> Unit,
    onDismiss: () -> Unit
) {
    val initial = row?.days?.getOrNull(day)
    val range = UiFormatters.formatTimeRange(row?.time.orEmpty())
    fun preferred(weekday: Int) = if (weekday == today && nowMinutes in 8 * 60..20 * 60)
        ((nowMinutes + 14) / 15) * 15 else 9 * 60
    fun suggested(weekday: Int) = suggestManualTime(scheduleSlots, weekday, preferred(weekday))
    val initialWindow = remember(slot, day) { suggested(day) ?: ManualTimeWindow(9 * 60, 10 * 60) }
    var weekday by rememberSaveable(slot, day) { mutableIntStateOf(day) }
    var name by rememberSaveable(slot, day) { mutableStateOf(initial?.name.orEmpty()) }
    var teacher by rememberSaveable(slot, day) { mutableStateOf(initial?.teacher.orEmpty()) }
    var room by rememberSaveable(slot, day) { mutableStateOf(initial?.room.orEmpty()) }
    var start by rememberSaveable(slot, day) {
        mutableIntStateOf(scheduleMinutes(range.substringBefore('–')) ?: initialWindow.start)
    }
    var end by rememberSaveable(slot, day) {
        mutableIntStateOf(scheduleMinutes(range.substringAfter('–', "")) ?: initialWindow.end)
    }
    var timeCustomized by rememberSaveable(slot, day) { mutableStateOf(slot != null) }
    var dayExpanded by rememberSaveable(slot, day) { mutableStateOf(false) }
    var detailsExpanded by rememberSaveable(slot, day) { mutableStateOf(teacher.isNotBlank() || room.isNotBlank()) }
    var picker by rememberSaveable(slot, day) { mutableStateOf<String?>(null) }
    var error by rememberSaveable(slot, day) { mutableStateOf<String?>(null) }
    var confirmDelete by rememberSaveable(slot, day) { mutableStateOf(false) }
    var submitting by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val scheme = MaterialTheme.colorScheme
    val unavailable = slot != null && row == null
    val allowed = !busy && !submitting && !unavailable
    val conflict = remember(scheduleSlots, weekday, start, end, slot) {
        manualTimeConflict(scheduleSlots, weekday, start, end, slot)
    }
    val draft = ManualClassChange(slot, false, weekday, manualClockLabel(start), manualClockLabel(end), name, teacher, room)
    fun hideKeyboard() {
        focus.clearFocus(force = true)
        keyboard?.hide()
    }

    fun submit(change: ManualClassChange) {
        if (!allowed) return
        val validation = change.validationError() ?: if (change.delete) null else conflict
        if (validation != null) {
            error = validation
            return
        }
        hideKeyboard()
        error = null
        submitting = true
        onChange(change) { result ->
            submitting = false
            error = result
            if (result == null) onDismiss()
        }
    }

    AppSheet(title = if (slot == null) "New class" else "Edit class", onDismiss = {
        if (!submitting) onDismiss()
    }) {
        Column(Modifier.fillMaxWidth().padding(horizontal = AppSpace.sheetGutter),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (unavailable) {
                Text("This class is no longer in your timetable.")
                DshSecondaryButton("Close", onClick = onDismiss, modifier = Modifier.fillMaxWidth())
            } else if (confirmDelete) {
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                    Text("Remove $name from your timetable? Your existing recordings will be kept.")
                    error?.let { Text(it, color = scheme.error) }
                }
                DshPrimaryButton("Remove class", enabled = allowed, danger = true,
                    onClick = { submit(ManualClassChange(slot = slot, delete = true)) }, modifier = Modifier.fillMaxWidth())
                DshSecondaryButton("Cancel", enabled = !submitting, onClick = { confirmDelete = false },
                    modifier = Modifier.fillMaxWidth())
            } else {
                // Keep the save action outside the scroll area. When the IME takes space
                // only form content scrolls; the footer remains reachable.
                Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    DshTextField(value = name, onValueChange = {
                        if (allowed && it.length <= 256) { name = it; error = null }
                    }, label = "Course name", placeholder = "e.g. Accounting",
                        modifier = Modifier.semantics { contentDescription = "Course name" })
                    ListPageCard {
                        ListPageRow(title = "Every ${MANUAL_DAY_NAMES[weekday.coerceIn(0, 6)]}",
                            icon = DshIcons.CalendarMonth, onClick = if (allowed) {
                                { hideKeyboard(); dayExpanded = !dayExpanded }
                            } else null,
                            trailing = {
                                Icon(if (dayExpanded) DshIcons.ExpandLess else DshIcons.ExpandMore,
                                    contentDescription = if (dayExpanded) "Hide weekdays" else "Change weekday")
                            })
                        if (dayExpanded) {
                            WeekdayChooser(weekday, allowed) { index ->
                                weekday = index
                                dayExpanded = false
                                error = null
                                if (!timeCustomized) suggested(index)?.let { start = it.start; end = it.end }
                            }
                        }
                    }
                    TimeChoicePair(start, end, allowed,
                        onStart = { hideKeyboard(); picker = "start" },
                        onEnd = { hideKeyboard(); picker = "end" })
                    val issue = error ?: conflict
                    if (issue != null) Text(issue, style = MaterialTheme.typography.bodySmall, color = scheme.error,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    else if (slot == null && !timeCustomized) Text(
                        "Suggested time",
                        color = scheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall
                    )
                    ListPageCard {
                        ListPageRow(title = "Room and teacher",
                            subtitle = listOf(room, teacher).filter(String::isNotBlank)
                                .joinToString(" · ").takeIf(String::isNotBlank),
                            onClick = if (allowed) ({ hideKeyboard(); detailsExpanded = !detailsExpanded }) else null,
                            trailing = { Icon(if (detailsExpanded) DshIcons.ExpandLess else DshIcons.ExpandMore, null) })
                        if (detailsExpanded) Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            DshTextField(value = room, onValueChange = {
                                if (allowed && it.length <= 256) { room = it; error = null }
                            }, label = "Room (optional)", modifier = Modifier.semantics { contentDescription = "Room" })
                            DshTextField(value = teacher, onValueChange = {
                                if (allowed && it.length <= 256) { teacher = it; error = null }
                            }, label = "Teacher (optional)", modifier = Modifier.semantics { contentDescription = "Teacher" })
                        }
                    }
                    if (slot != null) DshSecondaryButton("Remove class", icon = DshIcons.DeleteOutline,
                        danger = true, enabled = allowed, modifier = Modifier.fillMaxWidth(),
                        onClick = { hideKeyboard(); confirmDelete = true; error = null })
                }
                DshPrimaryButton(label = if (submitting) "Saving…" else "Save class",
                    enabled = allowed && conflict == null && draft.validationError() == null,
                    modifier = Modifier.fillMaxWidth(), onClick = { submit(draft) })
            }
        }
    }

    picker?.let { target ->
        ClockChoiceDialog(
            title = if (target == "start") "Start time" else "End time",
            value = if (target == "start") start else end,
            onDismiss = { picker = null },
            onSelect = { chosen ->
                if (allowed) {
                    if (target == "start") {
                        // Moving the beginning should slide the ending by the same
                        // duration, so users don't need to edit both for most classes.
                        val duration = (end - start).coerceAtLeast(1)
                        start = chosen
                        end = (chosen + duration).coerceAtMost(23 * 60 + 59)
                    } else end = chosen
                    timeCustomized = true
                    error = null
                }
                picker = null
            }
        )
    }
}

/** One complete row when possible; otherwise evenly balance rows without tiny targets. */
internal fun weekdayRows(availableDp: Float, fontScale: Float): List<IntRange> {
    val minCell = maxOf(48f, 34f * fontScale + 8f)
    val fits = (availableDp / minCell).toInt().coerceAtLeast(1)
    if (fits >= 7) return listOf(0..6)
    val maxColumns = minOf(fits, 4)
    val rowCount = (7 + maxColumns - 1) / maxColumns
    var next = 0
    return List(rowCount) { row ->
        val count = 7 / rowCount + if (row < 7 % rowCount) 1 else 0
        (next until next + count).also { next += count }
    }
}

@Composable
internal fun WeekdayChooser(day: Int, enabled: Boolean, onSelect: (Int) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val scale = LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp)) {
        val rows = weekdayRows(maxWidth.value, scale)
        val columns = rows.maxOf { it.count() }
        Column(Modifier.fillMaxWidth().selectableGroup(),
            horizontalAlignment = Alignment.CenterHorizontally) {
            rows.forEach { indices ->
                // Reuse the same cell width in every row. Center a shorter last row
                // instead of stretching its segments or leaving a blank column.
                Row(Modifier.fillMaxWidth(indices.count() / columns.toFloat())) {
                    indices.forEach { index ->
                        val selected = index == day
                        val name = MANUAL_DAY_NAMES[index]
                        Box(Modifier.weight(1f).heightIn(min = 48.dp)
                            .clip(AppShape.radiusSm)
                            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton,
                                onClick = { onSelect(index) })
                            .semantics { contentDescription = name },
                            contentAlignment = Alignment.Center) {
                            // Both rest and selected states occupy the whole segment.
                            // Keep the painted geometry independent of the label width.
                            Box(Modifier.matchParentSize().padding(2.dp).clip(AppShape.radiusSm)
                                .background(if (selected) scheme.primary
                                    else scheme.onSurface.copy(alpha = .065f)))
                            Text(name.take(3), maxLines = 1, softWrap = false,
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                color = if (selected) scheme.onPrimary else scheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 10.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun TimeChoicePair(start: Int, end: Int, enabled: Boolean, onStart: () -> Unit, onEnd: () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth < (260 * LocalDensity.current.fontScale).dp) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                TimeChoice("Starts", start, enabled, Modifier.fillMaxWidth(), onStart)
                TimeChoice("Ends", end, enabled, Modifier.fillMaxWidth(), onEnd)
            }
        } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TimeChoice("Starts", start, enabled, Modifier.weight(1f), onStart)
            TimeChoice("Ends", end, enabled, Modifier.weight(1f), onEnd)
        }
    }
}

@Composable
internal fun TimeChoice(label: String, minutes: Int, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    GlassSurface(modifier = modifier, shape = AppShape.radiusMd, contentPadding = PaddingValues(12.dp),
        enabled = enabled, onClick = onClick) {
        Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(manualClockLabel(minutes), style = MaterialTheme.typography.titleLarge.tabular())
            }
            Icon(DshIcons.Clock, contentDescription = null, modifier = Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Standard accessible Material clock, wrapped in our themed dialog. No keyboard required. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ClockChoiceDialog(title: String, value: Int, onDismiss: () -> Unit, onSelect: (Int) -> Unit) {
    val state = rememberTimePickerState(initialHour = value / 60, initialMinute = value % 60, is24Hour = true)
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.widthIn(max = 560.dp).fillMaxWidth(.94f), shape = AppShape.radiusLg,
            color = MaterialTheme.colorScheme.surfaceContainerHigh, tonalElevation = 0.dp) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(title, style = MaterialTheme.typography.titleLarge)
                BoxWithConstraints(Modifier.fillMaxWidth().weight(1f, fill = false)) {
                    val layout = if (maxWidth >= 500.dp) TimePickerLayoutType.Horizontal else TimePickerLayoutType.Vertical
                    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        // Material uses the current accent and 24-hour locale-independent range.
                        TimePicker(state = state, layoutType = layout)
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    DshSecondaryButton("Cancel", onClick = onDismiss, modifier = Modifier.weight(1f))
                    DshPrimaryButton("Set time", onClick = { onSelect(state.hour * 60 + state.minute) },
                        modifier = Modifier.weight(1f))
                }
            }
        }
    }
}
