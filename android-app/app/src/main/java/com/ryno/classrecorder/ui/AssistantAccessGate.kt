package com.ryno.classrecorder.ui

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** A new Activity/model must not re-enable the server after the user switches it off. */
internal object AssistantAccessGate {
    private val lock = Mutex()

    suspend fun restore(readChoice: () -> Boolean, apply: (Boolean) -> Unit) {
        lock.withLock { apply(readChoice()) }
    }

    suspend fun set(enabled: Boolean, save: (Boolean) -> Unit, apply: (Boolean) -> Unit) {
        lock.withLock {
            if (enabled) {
                apply(true)
                save(true)
            } else {
                // Even a preference write failure must not prevent stopping the live service.
                try { save(false) } finally { apply(false) }
            }
        }
    }
}
