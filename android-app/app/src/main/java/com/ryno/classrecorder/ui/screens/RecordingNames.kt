package com.ryno.classrecorder.ui.screens

import com.ryno.classrecorder.core.AppDefaults
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Mirrors the Rust on-disk filename (before collision suffixes), not ZIP export naming rules. */
internal object RecordingNames {
    private const val STEM_BYTES = 120
    val dateFormats = listOf("yyyy-MM-dd", "MM-dd", "yyyyMMdd", "yyyy.MM.dd", "dd-MM-yyyy", "MM.dd", "MMM dd", "yyyy-MM-dd EEE")
    private val formatters = (dateFormats + listOf("yyyy", "MM", "dd", "EEE")).associateWith {
        DateTimeFormatter.ofPattern(it, Locale.US)
    }
    fun dateFormat(raw: String) = raw.trim().takeIf { it in dateFormats } ?: AppDefaults.DATE_FORMAT
    fun styleExample(raw: String) = LocalDate.of(2026, 11, 18).format(formatters.getValue(dateFormat(raw)))

    private val placeholders = Regex("""\{[^\{\}]+\}""")

    fun preview(template: String, style: String, course: String, room: String, teacher: String, slot: String, date: LocalDate, time: String): String {
        fun format(pattern: String) = date.format(formatters.getValue(pattern))
        val formatted = format(dateFormat(style))
        val courseName = course.trim().ifEmpty { "Uncategorized" }
        val values = mapOf(
            "{course}" to courseName, "{class}" to courseName, "{room}" to room.trim(),
            "{teacher}" to teacher.trim(), "{time}" to time, "{slot}" to slot.trim(), "{date}" to formatted,
            "{year}" to format("yyyy"), "{month}" to format("MM"), "{day}" to format("dd"), "{weekday}" to format("EEE"),
            "{lesson number}" to "1", "{lesson_number}" to "1", "{lession number}" to "1", "{lession_number}" to "1",
            "{lesson}" to "1", "{lession}" to "1"
        )
        val pattern = template.trim().ifEmpty { AppDefaults.FILENAME_TEMPLATE }
        val clean = segment(sequence {
            var start = 0
            for (m in placeholders.findAll(pattern)) {
                yield(pattern.substring(start, m.range.first))
                yield(values[m.value] ?: m.value)
                start = m.range.last + 1
            }
            yield(pattern.substring(start))
        })
        val stem = if (clean == "Uncategorized" && courseName != "Uncategorized") {
            "${formatted}_${time}_${segment(sequenceOf(courseName))}"
        } else clean
        return (if (stem.endsWith(".m4a", ignoreCase = true)) stem.dropLast(4) else stem) + ".m4a"
    }

    /** Count complete Unicode scalar values, not UTF-16 chars; stay within Android's file budget. */
    private fun segment(pieces: Sequence<String>): String {
        val result = StringBuilder()
        var bytes = 0
        outer@ for (piece in pieces) {
            var pos = 0
            while (pos < piece.length) {
                val raw = piece.codePointAt(pos)
                pos += Character.charCount(raw)
                val cp = if (raw in 0xD800..0xDFFF) 0xFFFD
                    else if (Character.isISOControl(raw) || raw in forbidden) '_'.code else raw
                if (result.isEmpty() && (cp == '.'.code || Character.isWhitespace(cp) || Character.isSpaceChar(cp))) continue
                val size = when { cp < 0x80 -> 1; cp < 0x800 -> 2; cp < 0x10000 -> 3; else -> 4 }
                if (bytes + size > STEM_BYTES) break@outer
                result.appendCodePoint(cp)
                bytes += size
            }
        }
        return result.toString().trimEnd { it == '.' || it.isWhitespace() }.ifEmpty { "Uncategorized" }
    }

    private val forbidden = "/\\:*?\"<>|".map(Char::code).toSet()
}
