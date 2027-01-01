package com.ryno.classrecorder.core

import com.ryno.classrecorder.core.RecordingLiveUpdatePolicy.Route
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingLiveUpdatePolicyTest {
    private fun plan(
        sdk: Int = 36,
        manufacturer: String = "Google",
        brand: String = "google",
        active: Boolean = true,
        allowed: Boolean = true,
        dismissed: Boolean = false
    ) = RecordingLiveUpdatePolicy.route(sdk, manufacturer, brand, active, allowed, dismissed)

    @Test fun stockAndroid16RequestsOnlyAnActualPermittedTake() {
        assertEquals(Route.AndroidLiveUpdate, plan())
        assertEquals(Route.AndroidLiveUpdate, plan(sdk = 37))
        assertEquals(Route.Legacy, plan(active = false))
        assertEquals(Route.Legacy, plan(allowed = false))
        assertEquals(Route.Legacy, plan(dismissed = true))
        assertFalse(RecordingLiveUpdatePolicy.mayCheckPlatform(36, "Google", "google", false))
    }

    @Test fun olderVersionsAlwaysKeepTheirLegacyNotification() {
        for (sdk in 29..35) {
            assertEquals(Route.Legacy, plan(sdk = sdk))
            assertEquals(Route.Legacy, plan(sdk = sdk, manufacturer = "Xiaomi", brand = "Redmi"))
            assertFalse(RecordingLiveUpdatePolicy.mayCheckPlatform(sdk, "Google", "google", true))
        }
    }

    @Test fun XiaomiFamilyNeverUsesTheNewStockPathEvenDuringPermissionOrStartTransitions() {
        for ((manufacturer, brand) in listOf("Xiaomi" to "Xiaomi", "Xiaomi" to "Redmi", "XIAOMI" to "POCO",
            "Redmi" to "redmi", "POCO" to "poco")) {
            for (active in listOf(false, true)) for (allowed in listOf(false, true)) {
                assertEquals(Route.XiaomiFocus, plan(manufacturer = manufacturer, brand = brand, active = active, allowed = allowed))
                assertFalse(RecordingLiveUpdatePolicy.mayCheckPlatform(36, manufacturer, brand, active))
            }
        }
        assertFalse(RecordingLiveUpdatePolicy.isXiaomiFamily("Samsung", "samsung"))
        assertFalse(RecordingLiveUpdatePolicy.isXiaomiFamily("Other Xiaomi", "Other"))
        assertTrue(RecordingLiveUpdatePolicy.mayCheckPlatform(36, "Google", "google", true))
    }

    @Test fun runningUsesNativeChronometerAndPausedUsesStaticShortText() {
        assertNull(RecordingLiveUpdatePolicy.platformCriticalText(false))
        assertTrue(RecordingLiveUpdatePolicy.useChronometer(false))
        assertEquals("Paused", RecordingLiveUpdatePolicy.platformCriticalText(true))
        assertFalse(RecordingLiveUpdatePolicy.useChronometer(true))
        assertEquals("android.requestPromotedOngoing", RecordingLiveUpdatePolicy.REQUEST_PROMOTED_ONGOING)
    }
}
