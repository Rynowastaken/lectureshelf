package com.ryno.classrecorder.ui

import com.ryno.classrecorder.core.RecordingRecord

/** Exact selection at picker launch, not a live "all" query. Only compact IDs enter saved state. */
internal data class RecordingExportSelection(val format: ExportFormat, val ids: Set<String>) {
    fun encode(): ArrayList<String> = ArrayList<String>(ids.size + 1).apply {
        add(format.name)
        addAll(ids)
    }

    fun resolve(records: List<RecordingRecord>): List<RecordingRecord>? {
        val matching = records.filter { it.status == "completed" && it.id in ids }
        return matching.takeIf { it.size == ids.size && it.map { rec -> rec.id }.toSet() == ids }
    }

    companion object {
        const val SAVED_KEY = "recordings.picker.selection.v1"

        fun decode(encoded: List<String>?): RecordingExportSelection? {
            if (encoded == null || encoded.size < 2) return null
            val format = ExportFormat.entries.firstOrNull { it.name == encoded.first() } ?: return null
            val ids = encoded.drop(1).toSet()
            if (ids.size != encoded.size - 1 || ids.any { it.isBlank() }) return null
            if (format == ExportFormat.SINGLE_AUDIO && ids.size != 1) return null
            return RecordingExportSelection(format, ids)
        }

        fun prepare(target: ExportTarget, format: ExportFormat, records: List<RecordingRecord>): RecordingExportSelection? {
            val completed = records.filter { it.status == "completed" }
            val ids = when (target) {
                ExportTarget.All -> completed.map { it.id }.toSet()
                is ExportTarget.Course -> completed.filter { it.courseName.ifBlank { "Uncategorized" } == target.courseName }.map { it.id }.toSet()
                is ExportTarget.Selected -> target.ids
            }
            if (ids.isEmpty() || ids.any { it.isBlank() } || (format == ExportFormat.SINGLE_AUDIO && ids.size != 1)) return null
            return RecordingExportSelection(format, ids.toSet()).takeIf { it.resolve(completed) != null }
        }
    }
}
