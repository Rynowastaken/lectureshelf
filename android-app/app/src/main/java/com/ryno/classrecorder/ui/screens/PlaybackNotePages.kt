package com.ryno.classrecorder.ui.screens

/** Bound Compose text layouts without dropping stored notes or splitting UTF-16 pairs. */
internal object PlaybackNotePages {
    const val EDIT_PAGE_CHARS = 8192
    const val PREVIEW_ROWS = 24
    const val PREVIEW_CHARS = 768
    const val STATE_BUDGET = 16384

    fun chunks(text: String): List<String> {
        if (text.length <= EDIT_PAGE_CHARS) return listOf(text)
        val out = arrayListOf<String>()
        var from = 0
        while (from < text.length) {
            var to = minOf(text.length.toLong(), from.toLong() + EDIT_PAGE_CHARS).toInt()
            if (to < text.length && Character.isSurrogatePair(text[to - 1], text[to])) to--
            out += text.substring(from, to)
            from = to
        }
        return out
    }

    data class Preview(val lines: List<String>, val hasNext: Boolean)
    fun preview(text: String, page: Int): Preview {
        val lines = text.lineSequence().filter { it.isNotBlank() }.drop(page.coerceAtLeast(0) * PREVIEW_ROWS)
            .take(PREVIEW_ROWS + 1).map { if (it.length <= PREVIEW_CHARS) it else it.take(PREVIEW_CHARS) + "…" }.toList()
        return Preview(lines.take(PREVIEW_ROWS), lines.size > PREVIEW_ROWS)
    }

    /** Many marks in one pixel column need only one draw call. Original markers stay clickable in Notes. */
    fun markers(text: String, durationMs: Long): List<Long> {
        if (durationMs <= 0) return emptyList()
        val buckets = arrayOfNulls<Long>(256)
        for (line in text.lineSequence()) {
            if (!line.startsWith('[')) continue
            val mark = CaptureMarks.parseLine(line.take(PREVIEW_CHARS))?.first ?: continue
            if (mark !in 0..durationMs) continue
            val index = (mark.toDouble() / durationMs * buckets.lastIndex).toInt().coerceIn(buckets.indices)
            if (buckets[index] == null) buckets[index] = mark
        }
        return buckets.filterNotNull()
    }
}
