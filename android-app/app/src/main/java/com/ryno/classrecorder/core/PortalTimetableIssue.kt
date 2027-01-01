package com.ryno.classrecorder.core

/** API data is never a browser page. Keep errors in native recovery UI. */
internal enum class PortalTimetableIssue {
    LOGIN_REQUIRED, INVALID_RESPONSE;

    companion object {
        fun fromResponse(code: String?, hasPeriods: Boolean): PortalTimetableIssue? = when {
            code == "EPORTAL_LOGIN_REQUIRED" -> LOGIN_REQUIRED
            hasPeriods -> null
            else -> INVALID_RESPONSE
        }
    }
}

/** A bounded, structural preflight before returning API data to the authoritative Rust importer. */
internal data class PortalPeriodShape(val slot: Any?, val time: Any?, val days: List<Any?>?)

internal object PortalTimetableValidation {
    private const val MAX_PERIODS = 512
    private const val MAX_LABEL_BYTES = 4096
    private val clock = Regex("""([0-9]{1,2}):([0-9]{1,2})""")
    private fun bytes(s: String) = s.toByteArray(Charsets.UTF_8).size
    private fun minute(s: String): Int? {
        val match = clock.matchEntire(s.trim()) ?: return null
        val h = match.groupValues[1].toInt()
        val m = match.groupValues[2].toInt()
        return if (h in 0..23 && m in 0..59) 60 * h + m else null
    }

    private fun validTime(value: Any?): Boolean {
        val time = value as? String ?: return false
        if (bytes(time) > 128) return false
        val parts = time.replace('～', '~').replace('-', '~').replace('–', '~').replace('—', '~').split('~')
        if (parts.size != 2) return false
        val start = minute(parts[0]) ?: return false
        val end = minute(parts[1]) ?: return false
        return start < end
    }

    private fun validCell(cell: Any?): Boolean {
        if (cell == null || cell is String && cell.isBlank()) return true
        val course = cell as? Map<*, *> ?: return false
        if (course.isEmpty()) return true
        fun field(vararg keys: String): Any? {
            val key = keys.firstOrNull { course.containsKey(it) } ?: return null
            return course[key]
        }
        val name = field("name", "courseName") as? String ?: return false
        if (bytes(name) > MAX_LABEL_BYTES) return false
        if (name.isBlank()) return true
        return listOf(field("teacher"), field("room", "location"), field("color")).all {
            it == null || it is String && bytes(it) <= MAX_LABEL_BYTES
        }
    }

    fun validPeriods(periods: List<PortalPeriodShape>?): Boolean {
        if (periods == null || periods.size !in 1..MAX_PERIODS) return false
        return periods.all { row ->
            val slot = when (val value = row.slot) {
                is String -> value.trim()
                is Int, is Long, is Short, is Byte -> value.toString()
                else -> return@all false
            }
            slot.isNotEmpty() && bytes(slot) <= 256 && validTime(row.time) &&
                row.days?.let { it.size == 7 && it.all(::validCell) } == true
        }
    }
}
