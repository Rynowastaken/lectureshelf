package com.ryno.classrecorder.ui

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Coordinates reads that separately fetch a version, fetch rows and publish those rows. */
internal class RecordingDataGate {
    private val refreshLock = Mutex()

    @Volatile
    var startupReady: Boolean = false
        private set

    /** No UI capture or combine may prepare a new DB row while orphan recovery scans it. */
    fun <T> finishStartupRecovery(recover: () -> T): T {
        try {
            return recover()
        } finally {
            startupReady = true
        }
    }

    /** Even same-version snapshots must not overtake each other and resurrect deleted rows. */
    suspend fun publishSnapshot(readAndPublish: () -> Unit) {
        refreshLock.withLock { readAndPublish() }
    }
}
