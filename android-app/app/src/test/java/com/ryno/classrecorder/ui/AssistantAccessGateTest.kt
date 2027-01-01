package com.ryno.classrecorder.ui

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantAccessGateTest {
    @Test fun firstLaunchDefaultAndExplicitOffSurviveModelRecreation() = runBlocking {
        var stored: Boolean? = null
        var running = false
        val restore: suspend () -> Unit = {
            AssistantAccessGate.restore({ stored ?: true }) { running = it }
        }
        restore()
        assertTrue(running)
        AssistantAccessGate.set(false, { stored = it }) { running = it }
        assertFalse(running)
        restore()
        assertFalse(running)
        AssistantAccessGate.set(true, { stored = it }) { running = it }
        running = false // New process.
        restore()
        assertTrue(running)
    }

    @Test fun revocationIsAttemptedEvenWhenPreferencesCannotBeWritten() = runBlocking {
        var stopped = false
        assertTrue(runCatching {
            AssistantAccessGate.set(false, { error("synthetic storage failure") }) { stopped = !it }
        }.isFailure)
        assertTrue(stopped)
    }

    @Test fun failedBindDoesNotPersistAnEnableButFailedStopKeepsExplicitOff() = runBlocking {
        var stored: Boolean? = null
        assertTrue(runCatching {
            AssistantAccessGate.set(true, { stored = it }) { error("synthetic bind failure") }
        }.isFailure)
        assertNull(stored)
        assertTrue(runCatching {
            AssistantAccessGate.set(false, { stored = it }) { error("synthetic stop failure") }
        }.isFailure)
        assertEquals(false, stored)
    }
}
