package com.ryno.classrecorder.ui.screens

/** Structured editing is a view onto the existing template, not a second format.
 * Unknown placeholders, handwritten text and custom separators survive a reorder. */
internal object FilenameParts {
    val labels = linkedMapOf(
        "class" to "Class", "date" to "Date", "time" to "Time", "room" to "Room",
        "teacher" to "Teacher", "lesson number" to "Lesson number", "slot" to "Period",
    )
    private val token = Regex("""\{([^\{\}]+)\}""")
    fun included(template: String) = token.findAll(template)
        .map { it.groupValues[1] }.filter { it in labels }.distinct().toList()

    fun toggle(template: String, part: String): String {
        if (part !in labels) return template
        if (part !in included(template)) {
            return if (template.isBlank()) "{$part}" else "${template}_{${part}}"
        }
        val text = StringBuilder(template)
        token.findAll(template).filter { it.groupValues[1] == part }.toList().asReversed().forEach {
            var left = it.range.first
            var right = it.range.last + 1
            if (left > 0 && text[left - 1] == '_') left--
            else if (right < text.length && text[right] == '_') right++
            text.delete(left, right)
        }
        return text.toString()
    }

    fun move(template: String, part: String, steps: Int): String {
        val included = included(template).toMutableList()
        val old = included.indexOf(part)
        if (old < 0) return template
        val position = (old + steps).coerceIn(0, included.lastIndex)
        if (position == old) return template
        included.add(position, included.removeAt(old))
        val occurrences = token.findAll(template).groupingBy { it.groupValues[1] }.eachCount()
        val replacements = included.flatMap { name -> List(occurrences.getValue(name)) { "{$name}" } }.iterator()
        return token.replace(template) { if (it.groupValues[1] in labels) replacements.next() else it.value }
    }
}
