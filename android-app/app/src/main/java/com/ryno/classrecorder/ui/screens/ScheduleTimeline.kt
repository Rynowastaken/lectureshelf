package com.ryno.classrecorder.ui.screens

import com.ryno.classrecorder.core.CourseSlot
import com.ryno.classrecorder.core.RecordingRecord
import java.text.BreakIterator
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

/** A real, completed clip from this course, period, and local calendar day only. */
internal fun scheduleRecordingsOn(
    recordings: List<RecordingRecord>,
    date: LocalDate,
    zone: ZoneId = ZoneId.systemDefault()
): Map<Pair<String, String>, RecordingRecord> {
    val latest = mutableMapOf<Pair<String, String>, RecordingRecord>()
    for (recording in recordings) {
        if (recording.status != "completed" || recording.startedAt <= 0 || recording.slot.isBlank()) continue
        if (UiFormatters.toLocalDate(recording.startedAt, zone) != date) continue
        val key = recording.courseName to recording.slot
        val old = latest[key]
        if (old == null || UiFormatters.normalizeEpochMillis(recording.startedAt) >
            UiFormatters.normalizeEpochMillis(old.startedAt)) {
            latest[key] = recording
        }
    }
    return latest
}

internal fun scheduleMinutes(clock: String): Int? {
    val parts = clock.trim().split(':')
    if (parts.size != 2) return null
    val hours = parts[0].toIntOrNull()?.takeIf { it in 0..23 } ?: return null
    val minutes = parts[1].toIntOrNull()?.takeIf { it in 0..59 } ?: return null
    return hours * 60 + minutes
}

/** A time-derived summary, independent of native "upcoming" lead time. */
internal data class ScheduleDayProgress(
    val completed: Int,
    val total: Int,
    val nextIndex: Int?,
    val minutesUntilNext: Int?,
    val lastEnd: Int,
    val inClass: Boolean
)

internal fun scheduleDayProgress(ranges: List<String>, nowMinutes: Int): ScheduleDayProgress? {
    if (ranges.isEmpty() || nowMinutes !in 0..1439) return null
    val intervals = ranges.map { range ->
        val start = scheduleMinutes(range.substringBefore('–')) ?: return null
        val end = scheduleMinutes(range.substringAfter('–', "")) ?: return null
        if (end <= start) return null
        start to end
    }
    val next = intervals.indices.filter { intervals[it].first > nowMinutes }
        .minByOrNull { intervals[it].first }
    return ScheduleDayProgress(
        completed = intervals.count { it.second <= nowMinutes },
        total = intervals.size,
        nextIndex = next,
        minutesUntilNext = next?.let { intervals[it].first - nowMinutes },
        lastEnd = intervals.maxOf { it.second },
        inClass = intervals.any { nowMinutes in it.first until it.second }
    )
}

private fun agendaInterval(range: String): Pair<Int, Int>? {
    val start = scheduleMinutes(range.substringBefore('–')) ?: return null
    val end = scheduleMinutes(range.substringAfter('–', "")) ?: return null
    return if (start < end) start to end else null
}

/** Sort presentation only, keeping identifiers and original-order ties intact. */
internal fun agendaOrder(ranges: List<String>): List<Int> = ranges.indices.sortedWith(
    compareBy<Int> { agendaInterval(ranges[it])?.first ?: Int.MAX_VALUE }.thenBy { it }
)

/** Match the native active-period tie break even when malformed rows exist. */
internal fun agendaActiveIndex(ranges: List<String>, nowMinutes: Int): Int? =
    ranges.indices.firstOrNull { i -> agendaInterval(ranges[i])?.let { nowMinutes in it.first until it.second } == true }

internal fun scheduleCountdown(minutes: Int): String {
    val h = minutes.coerceAtLeast(0) / 60
    val m = minutes.coerceAtLeast(0) % 60
    return when {
        h == 0 -> "${m}m"
        m == 0 -> "${h}h"
        else -> "${h}h ${m}m"
    }
}

internal fun scheduleInitial(name: String): String {
    val text = name.trim()
    if (text.isEmpty()) return "·"
    val end = BreakIterator.getCharacterInstance(Locale.ROOT).run { setText(text); next() }
    return text.substring(0, end).uppercase(Locale.ROOT)
}

/** Continuous logical index, bounded to the seven date cells, even in RTL. */
internal fun scheduleDragIndex(x: Float, width: Float, rtl: Boolean): Float {
    if (width <= 0f) return 0f
    val logical = if (rtl) width - x else x
    return (logical / width * 7f - .5f).coerceIn(0f, 6f)
}

/** Saveable, unambiguous identity: providers may reuse a period label for multiple classes. */
internal fun schedulePeriodKey(slot: String, time: String, course: CourseSlot): String =
    buildString {
        for (part in listOf(slot, time, course.name, course.room, course.teacher)) {
            append(part.length).append(':').append(part)
        }
    }

internal data class ManualTimeWindow(val start: Int, val end: Int)

internal fun manualClockLabel(minutes: Int): String {
    val bounded = minutes.coerceIn(0, 23 * 60 + 59)
    return String.format(Locale.ROOT, "%02d:%02d", bounded / 60, bounded % 60)
}

private fun occupiedClasses(
    slots: List<com.ryno.classrecorder.core.TimeSlotRow>,
    day: Int,
    exceptManual: String?
): List<Pair<ManualTimeWindow, String>> = slots.mapNotNull { row ->
    if (exceptManual != null && row.manual && row.slot == exceptManual) return@mapNotNull null
    val course = row.days.getOrNull(day)?.takeIf { it.name.isNotBlank() } ?: return@mapNotNull null
    val range = UiFormatters.formatTimeRange(row.time)
    val start = scheduleMinutes(range.substringBefore('–')) ?: return@mapNotNull null
    val end = scheduleMinutes(range.substringAfter('–', "")) ?: return@mapNotNull null
    if (start >= end) null else ManualTimeWindow(start, end) to course.name
}.sortedBy { it.first.start }

internal fun manualTimeConflict(
    slots: List<com.ryno.classrecorder.core.TimeSlotRow>,
    day: Int,
    start: Int,
    end: Int,
    exceptManual: String? = null
): String? {
    if (end <= start) return "End time must be later than start time"
    return occupiedClasses(slots, day, exceptManual).firstOrNull { (w, _) ->
        start < w.end && w.start < end
    }?.let { (w, course) -> "Overlaps $course (${manualClockLabel(w.start)}–${manualClockLabel(w.end)})" }
}

/**
 * Prefer one hour near the visible day's preferred starting time. Keep suggestions
 * in normal daytime hours when possible. A densely booked day may offer a short slot;
 * never silently suggest overlap, cross-midnight or the unsupported 24:00 endpoint.
 */
internal fun suggestManualTime(
    slots: List<com.ryno.classrecorder.core.TimeSlotRow>,
    day: Int,
    preferred: Int
): ManualTimeWindow? {
    val occupied = occupiedClasses(slots, day, null).map { it.first }
    val desired = preferred.coerceIn(0, 23 * 60 + 59)
    fun gaps(lo: Int, hi: Int): List<ManualTimeWindow> = buildList {
        var cursor = lo
        for (w in occupied) {
            if (w.end <= lo || w.start >= hi) continue
            val start = w.start.coerceIn(lo, hi)
            val end = w.end.coerceIn(lo, hi)
            if (start > cursor) add(ManualTimeWindow(cursor, start))
            cursor = maxOf(cursor, end)
        }
        if (cursor < hi) add(ManualTimeWindow(cursor, hi))
    }
    fun choose(windows: List<ManualTimeWindow>, wanted: Int, exactDuration: Boolean): ManualTimeWindow? =
        windows.mapNotNull { free ->
            val duration = if (exactDuration) wanted else (free.end - free.start).coerceAtMost(wanted)
            if (duration <= 0 || free.end - free.start < duration) null
            else {
                val start = desired.coerceIn(free.start, free.end - duration)
                ManualTimeWindow(start, start + duration)
            }
        }.minWithOrNull(compareBy<ManualTimeWindow> { kotlin.math.abs(it.start - desired) }
            .thenByDescending { it.end - it.start }.thenBy { it.start < desired })

    val daytime = gaps(8 * 60, 22 * 60)
    val wholeDay = gaps(0, 23 * 60 + 59)
    return choose(daytime, 60, true) ?: choose(wholeDay, 60, true)
        ?: choose(daytime, 60, false) ?: choose(wholeDay, 60, false)
}
