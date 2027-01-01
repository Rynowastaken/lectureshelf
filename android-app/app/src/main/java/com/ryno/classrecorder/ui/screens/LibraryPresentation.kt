package com.ryno.classrecorder.ui.screens

import com.ryno.classrecorder.core.RecordingRecord
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Browsing and reorder calculations are independent of the player and filesystem. */
internal object LibraryPresentation {
    fun course(rec: RecordingRecord): String = rec.courseName.ifBlank { "Uncategorized" }

    fun filter(records: List<RecordingRecord>, query: String, course: String?): List<RecordingRecord> {
        val q = query.trim()
        return records.filter { rec ->
            val name = LibraryPresentation.course(rec)
            (course == null || name == course) && (q.isEmpty() ||
                sequenceOf(name, rec.notes, rec.room, rec.teacher)
                    .plus(rec.tags.asSequence()).any { it.contains(q, ignoreCase = true) })
        }.sortedByDescending { it.startedAt }
    }

    /** Human reading labels; exact clocks remain in the player and file metadata. */
    fun durationLabel(ms: Long): String {
        val seconds = ms.coerceAtLeast(0L) / 1000L
        if (seconds < 60L) return "$seconds sec"
        val minutes = (seconds + 30L) / 60L
        val hours = minutes / 60L
        val remaining = minutes % 60L
        return if (hours == 0L) "$minutes min" else if (remaining == 0L) "$hours h" else "$hours h $remaining min"
    }

    fun dayLabel(date: LocalDate, today: LocalDate = LocalDate.now()): String = when (date) {
        today -> "Today"
        today.minusDays(1) -> "Yesterday"
        else -> date.format(DateTimeFormatter.ofPattern("EEE, MMM d", Locale.US))
    }

    fun summary(records: List<RecordingRecord>): String =
        "${records.size} ${if (records.size == 1) "recording" else "recordings"} · ${durationLabel(records.sumOf { it.durationMs.coerceAtLeast(0L) })}"

    /** Keep the order of the most recent lecture for each course, not alphabetical or by count. */
    fun groupByCourse(filtered: List<RecordingRecord>) = filtered.groupBy(::course)

    /** Return null on stale keys or impossible moves (also used by accessibility actions). */
    fun move(records: List<RecordingRecord>, id: String, direction: Int): List<RecordingRecord>? {
        if (direction != -1 && direction != 1) return null
        val from = records.indexOfFirst { it.id == id }
        if (from < 0 || from + direction !in records.indices) return null
        return records.toMutableList().apply { add(from + direction, removeAt(from)) }
    }
}
