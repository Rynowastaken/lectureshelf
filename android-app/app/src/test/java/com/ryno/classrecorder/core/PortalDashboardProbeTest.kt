package com.ryno.classrecorder.core

import org.junit.Assert.*
import org.junit.Test

class PortalDashboardProbeTest {
    private fun ready(probe: PortalDashboardProbe) = probe.apply {
        open()
        updateForeground(true)
        updatePageReady(true)
    }

    @Test fun onlyUserOpenedForegroundDashboardCanStart() {
        val gate = PortalDashboardProbe()
        gate.updateForeground(true)
        gate.updatePageReady(true)
        assertNull(gate.begin(100))
        gate.open()
        assertNull(gate.begin(100))
        gate.updatePageReady(true)
        gate.updateForeground(false)
        assertNull(gate.begin(100))
        gate.updateForeground(true)
        assertNotNull(gate.begin(100))
    }

    @Test fun navigationAndBackgroundInvalidateLateResults() {
        val gate = ready(PortalDashboardProbe())
        val first = gate.begin(100)!!
        gate.updateForeground(false)
        assertEquals(PortalDashboardProbe.Completion.Ignored, gate.complete(first, true, 200))
        gate.updateForeground(true)
        assertNull(gate.begin(200))
        val second = gate.begin(5_100)!!
        gate.updatePageReady(false)
        assertEquals(PortalDashboardProbe.Completion.Ignored, gate.complete(second, true, 5_200))
        gate.updatePageReady(true)
        val third = gate.begin(10_100)!!
        assertEquals(PortalDashboardProbe.Completion.Ignored, gate.complete(second, true, 10_200))
        assertEquals(PortalDashboardProbe.Completion.Import, gate.complete(third, true, 10_200))
        assertEquals(PortalDashboardProbe.Completion.Ignored, gate.complete(third, true, 10_201))
        assertNull(gate.begin(20_000))
    }

    @Test fun loginAndInvalidResultsRetryAtBoundedCadenceWithoutOverlap() {
        val gate = ready(PortalDashboardProbe(maxAttempts = 2, windowMs = 25_000, intervalMs = 5_000))
        val first = gate.begin(1_000)!!
        assertNull(gate.begin(1_001))
        assertEquals(PortalDashboardProbe.Completion.Retry, gate.complete(first, false, 1_010))
        assertEquals(4_990L, gate.nextDelay(1_010))
        assertNull(gate.begin(5_999))
        val second = gate.begin(6_000)!!
        assertEquals(PortalDashboardProbe.Completion.Retry, gate.complete(second, false, 6_100))
        assertTrue(gate.exhausted(6_100))
        assertNull(gate.nextDelay(20_000))
    }

    @Test fun strictDeadlineAndCloseDiscardLateResults() {
        val gate = ready(PortalDashboardProbe(windowMs = 7_500, requestTimeoutMs = 8_000))
        val run = gate.begin(1_000)!!
        assertEquals(8_500L, run.expiresAt)
        assertEquals(PortalDashboardProbe.Completion.Retry, gate.complete(run, true, 8_500))
        assertTrue(gate.exhausted(8_500))
        gate.open()
        gate.updatePageReady(true)
        val next = gate.begin(20_000)!!
        gate.close()
        assertEquals(PortalDashboardProbe.Completion.Ignored, gate.complete(next, true, 20_001))
        assertNull(gate.begin(25_000))
    }

    @Test fun savedBudgetDoesNotRestartPollingAfterConfigurationChange() {
        val gate = ready(PortalDashboardProbe(maxAttempts = 2))
        gate.begin(10_000)!!
        val restored = PortalDashboardProbe(maxAttempts = 2).apply {
            open(gate.budget())
            updateForeground(true)
            updatePageReady(true)
        }
        assertEquals(4_000L, restored.nextDelay(11_000))
        val second = restored.begin(15_000)!!
        assertEquals(PortalDashboardProbe.Completion.Retry, restored.complete(second, false, 15_500))
        assertNull(restored.begin(20_000))
        assertNull(restored.begin(250_000))
    }

    @Test fun requestIsStrictlySameOriginAndDoesNotFollowRedirects() {
        val portal = PortalScheduleEndpoint.parse("https://portal.example.com:8443")!!
        val start = PortalDashboardScript.start(portal, "safe_key", 8_000)
        assertTrue(start.contains("location.origin !== 'https://portal.example.com:8443'"))
        assertTrue(start.contains("window !== window.top"))
        assertTrue(start.contains("document.visibilityState !== 'visible'"))
        assertTrue(start.contains("fetch('/api/class-schedule'"))
        assertTrue(start.contains("credentials: 'same-origin'"))
        assertTrue(start.contains("mode: 'same-origin'"))
        assertTrue(start.contains("redirect: 'error'"))
        assertTrue(start.contains("reply.redirected"))
        assertTrue(start.contains("reply.url !== 'https://portal.example.com:8443/api/class-schedule'"))
        assertTrue(start.contains("size > 131072"))
        assertTrue(start.contains("state.controller.abort()"))
        assertThrows(IllegalArgumentException::class.java) {
            PortalDashboardScript.start(portal, "x';alert(1)//", 3_000)
        }
        assertTrue(PortalDashboardScript.read(portal, "safe_key").contains("location.origin !== 'https://portal.example.com:8443'"))
        assertTrue(PortalDashboardScript.abort(portal, "safe_key").contains("delete window['safe_key']"))
    }

    @Test fun validNonemptyPeriodsMustBeCompleteAndFreshEnoughForImporter() {
        val cells = listOf(null, mapOf("name" to "Synthetic course"), emptyMap<String, Any>(), "", null, null, null)
        val period = PortalPeriodShape("1", "08:10～09:00", cells)
        assertTrue(PortalTimetableValidation.validPeriods(listOf(period)))
        assertTrue(PortalTimetableValidation.validPeriods(listOf(period.copy(slot = 17))))
        assertFalse(PortalTimetableValidation.validPeriods(null))
        assertFalse(PortalTimetableValidation.validPeriods(emptyList()))
        assertFalse(PortalTimetableValidation.validPeriods(List(513) { period }))
        assertFalse(PortalTimetableValidation.validPeriods(listOf(period.copy(days = cells.dropLast(1)))))
        assertFalse(PortalTimetableValidation.validPeriods(listOf(period.copy(time = "09:00~08:10"))))
        assertFalse(PortalTimetableValidation.validPeriods(listOf(period.copy(slot = 1.5))))
        assertFalse(PortalTimetableValidation.validPeriods(listOf(period.copy(days = List(7) { mapOf("teacher" to "no name") }))))
        assertFalse(PortalTimetableValidation.validPeriods(listOf(period.copy(days = List(7) { mapOf("name" to "A", "room" to 12) }))))
        assertFalse(PortalTimetableValidation.validPeriods(listOf(period.copy(days = List(7) { mapOf("name" to "字".repeat(1500)) }))))
        assertEquals(PortalTimetableIssue.LOGIN_REQUIRED, PortalTimetableIssue.fromResponse("EPORTAL_LOGIN_REQUIRED", true))
    }
}
