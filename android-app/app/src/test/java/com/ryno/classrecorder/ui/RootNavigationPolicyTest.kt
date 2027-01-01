package com.ryno.classrecorder.ui

import com.ryno.classrecorder.core.RecordingRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RootNavigationPolicyTest {

    @Test
    fun clampTabIndexKeepsValidRangeAndFallsBackSafely() {
        assertEquals(0, MainViewModel.clampTabIndex(0))
        assertEquals(1, MainViewModel.clampTabIndex(1))
        assertEquals(1, MainViewModel.clampTabIndex(2))
        assertEquals(0, MainViewModel.clampTabIndex(-1))
        assertEquals(1, MainViewModel.clampTabIndex(99))
        assertEquals(0, MainViewModel.clampTabIndex(2, tabCount = 0))
    }

    @Test
    fun rootBackInterceptsOnlyOnNonTodayTabsWithoutOverlay() {
        // Today (tab 0): allow Back to exit app
        assertFalse(MainViewModel.shouldInterceptRootBack(currentTab = 0, overlayOpen = false))
        assertFalse(MainViewModel.shouldInterceptRootBack(currentTab = 0, overlayOpen = true))

        // Recordings (tab 1) with no overlay: return to Today
        assertTrue(MainViewModel.shouldInterceptRootBack(currentTab = 1, overlayOpen = false))
        assertTrue(MainViewModel.shouldInterceptRootBack(currentTab = 2, overlayOpen = false))

        // Overlays (PlaybackScreen / SettingsScreen) must always win Back over tab return
        assertFalse(MainViewModel.shouldInterceptRootBack(currentTab = 1, overlayOpen = true))
        assertFalse(MainViewModel.shouldInterceptRootBack(currentTab = 2, overlayOpen = true))
    }

    @Test
    fun olderSavedTabsRestoreToTheirSemanticDestination() {
        assertEquals(0, MainViewModel.migrateLegacyTab(null))
        assertEquals(0, MainViewModel.migrateLegacyTab(0))
        assertEquals(0, MainViewModel.migrateLegacyTab(1))
        assertEquals(1, MainViewModel.migrateLegacyTab(2))
        assertEquals(0, MainViewModel.migrateLegacyTab(99))
    }

    @Test
    fun liveRowsDoNotEnterPlaybackOrAggregateExports() {
        val done = RecordingRecord("done", "", "", "", "", "", 1L, 8L, "completed", "", emptyList())
        val live = done.copy(id = "active", status = "recording", durationMs = 0)
        assertEquals(listOf(done), MainViewModel.completedForLibrary(listOf(live, done)))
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
