package com.ryno.classrecorder.ui

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingDataGateTest {
    @Test fun newRowsAreBlockedUntilRecoveryReturnsOrFails() {
        val gate = RecordingDataGate()
        assertFalse(gate.startupReady)
        assertEquals(1, gate.finishStartupRecovery {
            assertFalse(gate.startupReady)
            1
        })
        assertTrue(gate.startupReady)

        val failed = RecordingDataGate()
        assertTrue(runCatching {
            failed.finishStartupRecovery { throw IllegalStateException("synthetic recovery failure") }
        }.isFailure)
        assertTrue(failed.startupReady)
    }

    @Test fun slowOldSnapshotCannotResurrectADeletedRecording() = runBlocking {
        val gate = RecordingDataGate()
        val database = AtomicReference(listOf("old"))
        val ui = AtomicReference(emptyList<String>())
        val oldRead = CountDownLatch(1)
        val finishOld = CountDownLatch(1)
        val old = launch(Dispatchers.IO) {
            gate.publishSnapshot {
                val stale = database.get()
                oldRead.countDown()
                check(finishOld.await(5, TimeUnit.SECONDS))
                ui.set(stale)
            }
        }
        try {
            check(oldRead.await(5, TimeUnit.SECONDS))
            database.set(emptyList())
            val newer = launch(start = CoroutineStart.UNDISPATCHED) {
                gate.publishSnapshot { ui.set(database.get()) }
            }
            // This refresh must suspend until the old rows are published.
            assertFalse(newer.isCompleted)
            finishOld.countDown()
            newer.join()
            old.join()
            assertEquals(emptyList<String>(), ui.get())
        } finally {
            finishOld.countDown()
        }
    }

    @Test fun failedSnapshotDoesNotBlockTheNextRefresh() = runBlocking {
        val gate = RecordingDataGate()
        assertTrue(runCatching {
            gate.publishSnapshot { error("synthetic read failure") }
        }.isFailure)
        var refreshed = false
        gate.publishSnapshot { refreshed = true }
        assertTrue(refreshed)
    }
}
