package com.ryno.classrecorder.ui.screens

/** On-disk representation is human-editable, exports with ordinary notes, and needs no migration. */
object CaptureMarks {
    private val marker = Regex("""^\[(?:(\d{1,12}):)?(\d{1,2}):([0-5]\d)\](?:[ \t]+(.*))?$""")
    private val newline = Regex("""[\r\n]+""")

    fun cleanCaption(note: String): String = note.replace(newline, " ").trim()

    fun formatLine(positionMs: Long, note: String): String {
        val time = UiFormatters.formatDuration(positionMs)
        val body = cleanCaption(note)
        return if (body.isEmpty()) "[$time]" else "[$time] $body"
    }

    fun parseLine(line: String): Pair<Long, String>? {
        val m = marker.matchEntire(line.trimEnd('\r')) ?: return null
        val hours = m.groupValues[1].toLongOrNull() ?: 0L
        val mins = m.groupValues[2].toInt()
        if (mins > 59 && m.groupValues[1].isNotEmpty()) return null
        val ms = ((hours * 60L + mins) * 60L + m.groupValues[3].toLong()) * 1000L
        return ms to m.groupValues[4].trim()
    }
}
