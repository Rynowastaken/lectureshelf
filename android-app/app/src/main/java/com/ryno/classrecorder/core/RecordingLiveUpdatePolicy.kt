package com.ryno.classrecorder.core

/** Decision is independent of Android classes so all device and permission paths are testable. */
internal object RecordingLiveUpdatePolicy {
    const val ANDROID_16 = 36
    // Public constant is named in API 36.1; Android 16's supported request extra is the same.
    const val REQUEST_PROMOTED_ONGOING = "android.requestPromotedOngoing"

    enum class Route { Legacy, XiaomiFocus, AndroidLiveUpdate }

    fun isXiaomiFamily(manufacturer: String, brand: String): Boolean =
        listOf(manufacturer, brand).any { name ->
            listOf("Xiaomi", "Redmi", "POCO").any { name.equals(it, ignoreCase = true) }
        }

    fun mayCheckPlatform(sdk: Int, manufacturer: String, brand: String, activeTake: Boolean): Boolean =
        sdk >= ANDROID_16 && activeTake && !isXiaomiFamily(manufacturer, brand)

    fun route(
        sdk: Int,
        manufacturer: String,
        brand: String,
        activeTake: Boolean,
        platformAllows: Boolean,
        dismissedThisTake: Boolean
    ): Route = when {
        sdk >= ANDROID_16 && isXiaomiFamily(manufacturer, brand) -> Route.XiaomiFocus
        mayCheckPlatform(sdk, manufacturer, brand, activeTake) && platformAllows && !dismissedThisTake ->
            Route.AndroidLiveUpdate
        else -> Route.Legacy
    }

    // Let SystemUI's elapsed chronometer tick itself. Static critical text would
    // replace it in the status chip rather than update as the recording advances.
    fun platformCriticalText(paused: Boolean): String? = if (paused) "Paused" else null

    fun useChronometer(paused: Boolean): Boolean = !paused
}
