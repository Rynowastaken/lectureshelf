package com.ryno.classrecorder.core

/**
 * A startup recovery scan must not mistake a preparing, recording, or
 * asynchronously finalizing row for a take orphaned by a previous process.
 * Registration and row creation are one operation as seen by the scanner.
 */
internal object CaptureOwnership {
    private val ids = mutableSetOf<String>()

    @Synchronized
    fun prepare(create: () -> RecordingRecord?): RecordingRecord? =
        create()?.also { ids += it.id }

    @Synchronized fun inUse(id: String): Boolean = id in ids
    @Synchronized fun release(id: String) { ids -= id }
}
