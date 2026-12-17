package com.ryno.classrecorder.core.audio

/**
 * Pure-Kotlin stable device matcher and active-mic resolver.
 *
 * Matching tiers:
 * 1. Exact (deviceType, address) when address is non-blank, with dual-mode BLE<->SCO cross-match
 *    fallback when both endpoints are Bluetooth and share the same normalized MAC address.
 * 2. Exact (deviceType, productName) with stable-address conflict guard (prevents BT/built-in
 *    false positives while allowing USB ALSA card=X;device=Y shifts to reconnect cleanly), plus
 *    dual-mode BLE<->SCO cross-match fallback with the same conflict guard.
 * 3. Unique analog device of same type (TYPE_WIRED_HEADSET only — never Bluetooth or USB).
 */
object AudioInputMatcher {

    /**
     * System default input heuristic for AudioSource.MIC when idle.
     * Note: Classic Bluetooth SCO ranks below built-in mic because Android's AudioSource.MIC
     * does not activate HFP SCO automatically without explicit communication routing.
     */
    private val AUTO_IDLE_PRIORITY: List<AudioInputCategory> = listOf(
        AudioInputCategory.USB_HEADSET,
        AudioInputCategory.USB_MIC,
        AudioInputCategory.WIRED_HEADSET,
        AudioInputCategory.BLUETOOTH_LE,
        AudioInputCategory.BUILTIN_MIC,
        AudioInputCategory.BLUETOOTH_SCO
    )

    private fun isStableAddressType(deviceType: Int): Boolean =
        deviceType == AudioDeviceTypes.TYPE_BLUETOOTH_SCO ||
            deviceType == AudioDeviceTypes.TYPE_BLE_HEADSET ||
            deviceType == AudioDeviceTypes.TYPE_BUILTIN_MIC

    private fun isAnalogMetadataLessType(deviceType: Int): Boolean =
        deviceType == AudioDeviceTypes.TYPE_WIRED_HEADSET

    fun predictSystemDefault(
        connected: List<AudioInputDevice>,
        excludeBluetooth: Boolean = false
    ): AudioInputDevice? =
        connected
            .asSequence()
            .filter { !excludeBluetooth || !it.descriptor.isBluetooth }
            .minByOrNull { device ->
                val idx = AUTO_IDLE_PRIORITY.indexOf(device.category)
                if (idx >= 0) idx else 99
            }

    private fun resolveAddressMatches(
        saved: SavedMicDescriptor,
        savedProd: String,
        matches: List<AudioInputDevice>
    ): MicMatchResult? {
        if (matches.size == 1) {
            return MicMatchResult.Matched(saved, matches.first(), MatchConfidence.EXACT_ADDRESS)
        }
        if (matches.size > 1 && savedProd.isNotEmpty()) {
            val narrowed = matches.filter {
                AudioInputClassifier.normalizeProductName(it.descriptor.productName)
                    .equals(savedProd, ignoreCase = true)
            }
            if (narrowed.size == 1) {
                return MicMatchResult.Matched(saved, narrowed.first(), MatchConfidence.EXACT_ADDRESS)
            }
            return MicMatchResult.FallbackToDefault(saved, MicFallbackReason.AMBIGUOUS_MATCH)
        }
        if (matches.size > 1) {
            return MicMatchResult.FallbackToDefault(saved, MicFallbackReason.AMBIGUOUS_MATCH)
        }
        return null
    }

    private fun matchesProductNameWithConflictGuard(
        candidate: AudioInputDevice,
        saved: SavedMicDescriptor,
        savedAddr: String,
        savedProd: String
    ): Boolean {
        val candProd = AudioInputClassifier.normalizeProductName(candidate.descriptor.productName)
        if (!candProd.equals(savedProd, ignoreCase = true)) return false

        if (isStableAddressType(saved.deviceType) || isStableAddressType(candidate.deviceType)) {
            val candAddr = AudioInputClassifier.normalizeAddress(candidate.descriptor.address)
            if (savedAddr.isNotEmpty() && candAddr.isNotEmpty() && savedAddr != candAddr) {
                return false
            }
        }
        return true
    }

    fun match(
        selection: AudioInputSelection,
        connected: List<AudioInputDevice>
    ): MicMatchResult {
        val saved = when (selection) {
            AudioInputSelection.Auto -> return MicMatchResult.Auto
            is AudioInputSelection.Specific -> selection.descriptor
        }

        val savedAddr = AudioInputClassifier.normalizeAddress(saved.address)
        val savedProd = AudioInputClassifier.normalizeProductName(saved.productName)

        // Tier 1: Exact (deviceType, address), then dual-mode BLE<->SCO address cross-match
        if (savedAddr.isNotEmpty()) {
            val exactAddrMatches = connected.filter {
                it.deviceType == saved.deviceType &&
                    AudioInputClassifier.normalizeAddress(it.descriptor.address) == savedAddr
            }
            resolveAddressMatches(saved, savedProd, exactAddrMatches)?.let { return it }

            if (saved.isBluetooth) {
                val crossBtAddrMatches = connected.filter {
                    it.descriptor.isBluetooth &&
                        it.deviceType != saved.deviceType &&
                        AudioInputClassifier.normalizeAddress(it.descriptor.address) == savedAddr
                }
                resolveAddressMatches(saved, savedProd, crossBtAddrMatches)?.let { return it }
            }
        }

        // Tier 2: Exact (deviceType, productName) with stable-address conflict guard,
        // then dual-mode BLE<->SCO productName cross-match with conflict guard
        if (savedProd.isNotEmpty()) {
            val exactNameMatches = connected.filter { candidate ->
                candidate.deviceType == saved.deviceType &&
                    matchesProductNameWithConflictGuard(candidate, saved, savedAddr, savedProd)
            }
            if (exactNameMatches.size == 1) {
                return MicMatchResult.Matched(
                    saved = saved,
                    device = exactNameMatches.first(),
                    confidence = MatchConfidence.TYPE_AND_PRODUCT_NAME
                )
            }
            if (exactNameMatches.size > 1) {
                return MicMatchResult.FallbackToDefault(saved, MicFallbackReason.AMBIGUOUS_MATCH)
            }

            if (saved.isBluetooth) {
                val crossBtNameMatches = connected.filter { candidate ->
                    candidate.descriptor.isBluetooth &&
                        candidate.deviceType != saved.deviceType &&
                        matchesProductNameWithConflictGuard(candidate, saved, savedAddr, savedProd)
                }
                if (crossBtNameMatches.size == 1) {
                    return MicMatchResult.Matched(
                        saved = saved,
                        device = crossBtNameMatches.first(),
                        confidence = MatchConfidence.TYPE_AND_PRODUCT_NAME
                    )
                }
                if (crossBtNameMatches.size > 1) {
                    return MicMatchResult.FallbackToDefault(saved, MicFallbackReason.AMBIGUOUS_MATCH)
                }
            }
        }

        // Tier 3: Unique analog type (3.5mm wired headset) or blank-metadata non-BT/non-USB
        val allowUniqueType = isAnalogMetadataLessType(saved.deviceType) ||
            (savedAddr.isEmpty() && savedProd.isEmpty() &&
                !saved.isBluetooth &&
                saved.deviceType != AudioDeviceTypes.TYPE_USB_DEVICE &&
                saved.deviceType != AudioDeviceTypes.TYPE_USB_HEADSET)

        if (allowUniqueType) {
            val typeMatches = connected.filter { it.deviceType == saved.deviceType }
            if (typeMatches.size == 1) {
                return MicMatchResult.Matched(
                    saved = saved,
                    device = typeMatches.first(),
                    confidence = MatchConfidence.UNIQUE_ANALOG_TYPE
                )
            }
        }

        return MicMatchResult.FallbackToDefault(saved, MicFallbackReason.UNAVAILABLE_BEFORE_START)
    }

    /**
     * Resolves the current idle [ActiveMicState] given selection, connected devices,
     * and Bluetooth permission state. Never mutates or clears the user's saved selection.
     */
    fun resolveIdleState(
        selection: AudioInputSelection,
        connected: List<AudioInputDevice>,
        hasBluetoothConnectPermission: Boolean
    ): ActiveMicState {
        val defaultDevice = predictSystemDefault(
            connected = connected,
            excludeBluetooth = !hasBluetoothConnectPermission
        )
        if (selection is AudioInputSelection.Specific &&
            selection.descriptor.isBluetooth &&
            !hasBluetoothConnectPermission
        ) {
            return ActiveMicState.FallbackToDefault(
                savedName = selection.descriptor.displayName.ifBlank { "Bluetooth mic" },
                fallbackDevice = defaultDevice,
                reason = MicFallbackReason.BLUETOOTH_PERMISSION_DENIED
            )
        }

        return when (val match = match(selection, connected)) {
            MicMatchResult.Auto -> ActiveMicState.SystemDefault(defaultDevice)
            is MicMatchResult.Matched -> ActiveMicState.PreferredActive(match.device)
            is MicMatchResult.FallbackToDefault -> ActiveMicState.FallbackToDefault(
                savedName = match.saved.displayName.ifBlank { "Saved mic" },
                fallbackDevice = defaultDevice,
                reason = match.reason
            )
        }
    }

    /**
     * Evaluates a device-list update while a recording take is active.
     *
     * Policy:
     * - If the currently active preferred device disappears mid-recording/mid-pause, transition to
     *   [ActiveMicState.FallbackToDefault] with `latchedForCurrentTake = true`.
     * - Once latched on Default for the current take, stay latched even if the preferred mic
     *   reconnects (setting `preferredReconnectedWhileLatched = true`) to avoid mid-take audio
     *   glitches; the next take automatically restores it.
     */
    fun onDevicesChangedDuringRecording(
        current: ActiveMicState,
        selection: AudioInputSelection,
        connected: List<AudioInputDevice>,
        isPaused: Boolean,
        hasBluetoothConnectPermission: Boolean = true
    ): ActiveMicState {
        val defaultDevice = predictSystemDefault(
            connected = connected,
            excludeBluetooth = !hasBluetoothConnectPermission
        )
        return when (current) {
            is ActiveMicState.SystemDefault -> ActiveMicState.SystemDefault(defaultDevice)

            is ActiveMicState.PreferredActive -> {
                val stillPresent = connected.any { it.matchesDeviceId(current.device.id) }
                if (stillPresent) {
                    current
                } else {
                    ActiveMicState.FallbackToDefault(
                        savedName = current.device.displayName,
                        fallbackDevice = defaultDevice,
                        reason = if (isPaused) {
                            MicFallbackReason.DISCONNECTED_WHILE_PAUSED
                        } else {
                            MicFallbackReason.DISCONNECTED_MID_RECORDING
                        },
                        latchedForCurrentTake = true,
                        preferredReconnectedWhileLatched = false
                    )
                }
            }

            is ActiveMicState.FallbackToDefault -> {
                val reconnected = if (current.latchedForCurrentTake && selection is AudioInputSelection.Specific) {
                    (!selection.descriptor.isBluetooth || hasBluetoothConnectPermission) &&
                        match(selection, connected) is MicMatchResult.Matched
                } else {
                    current.preferredReconnectedWhileLatched
                }
                current.copy(
                    fallbackDevice = defaultDevice,
                    preferredReconnectedWhileLatched = reconnected
                )
            }
        }
    }
}
