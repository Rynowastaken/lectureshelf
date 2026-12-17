package com.ryno.classrecorder.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RootNavigationPolicyTest {

    @Test
    fun clampTabIndexKeepsValidRangeAndFallsBackSafely() {
        assertEquals(0, MainViewModel.clampTabIndex(0))
        assertEquals(1, MainViewModel.clampTabIndex(1))
        assertEquals(2, MainViewModel.clampTabIndex(2))
        assertEquals(0, MainViewModel.clampTabIndex(-1))
        assertEquals(2, MainViewModel.clampTabIndex(99))
        assertEquals(0, MainViewModel.clampTabIndex(2, tabCount = 0))
    }

    @Test
    fun rootBackInterceptsOnlyOnNonRecorderTabsWithoutOverlay() {
        // Recorder (tab 0): allow Back to exit app
        assertFalse(MainViewModel.shouldInterceptRootBack(currentTab = 0, overlayOpen = false))
        assertFalse(MainViewModel.shouldInterceptRootBack(currentTab = 0, overlayOpen = true))

        // Schedule (tab 1) and Recordings (tab 2) with no overlay: return to Recorder
        assertTrue(MainViewModel.shouldInterceptRootBack(currentTab = 1, overlayOpen = false))
        assertTrue(MainViewModel.shouldInterceptRootBack(currentTab = 2, overlayOpen = false))

        // Overlays (PlaybackScreen / SettingsScreen) must always win Back over tab return
        assertFalse(MainViewModel.shouldInterceptRootBack(currentTab = 1, overlayOpen = true))
        assertFalse(MainViewModel.shouldInterceptRootBack(currentTab = 2, overlayOpen = true))
    }

    @Test
    fun activePlaybackIsOnlyClearedAfterRecordingsHaveLoaded() {
        // Cold recreation before Rust/SQLite recordings finish loading: do not prematurely clear
        assertFalse(
            MainViewModel.shouldClearActivePlayback(
                activePlaybackId = "rec-123",
                resolvedRecordingPresent = false,
                recordingsLoaded = false
            )
        )

        // Recordings loaded and target exists: keep playback open
        assertFalse(
            MainViewModel.shouldClearActivePlayback(
                activePlaybackId = "rec-123",
                resolvedRecordingPresent = true,
                recordingsLoaded = true
            )
        )

        // Recordings loaded and target no longer exists (e.g. deleted): clear playback overlay
        assertTrue(
            MainViewModel.shouldClearActivePlayback(
                activePlaybackId = "rec-123",
                resolvedRecordingPresent = false,
                recordingsLoaded = true
            )
        )

        // No active playback ID: nothing to clear
        assertFalse(
            MainViewModel.shouldClearActivePlayback(
                activePlaybackId = null,
                resolvedRecordingPresent = false,
                recordingsLoaded = true
            )
        )
    }
}
