package com.ryno.classrecorder.core.audio

import java.util.Locale

/**
 * Pure-Kotlin input device filtering, classification, deduplication, naming, and ordering.
 */
object AudioInputClassifier {

    private val WHITESPACE = Regex("""\s+""")
    private val ADDRESS_PREFIX = Regex("""^(?:@:|mic[_-]|builtin[_-]|internal[_-])""")
    private val BLUETOOTH_MAC = Regex("""^([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}$""")

    private val PLACEHOLDER_ADDRESSES = setOf(
        "00:00:00:00:00:00",
        "02:00:00:00:00:00"
    )

    private val GENERIC_PRODUCT_NAMES = setOf(
        "android",
        "unknown",
        "default",
        "usb",
        "usb audio",
        "usb-audio",
        "usb headset",
        "usb mic",
        "usb microphone",
        "headset",
        "wired headset",
        "built-in mic",
        "builtin mic",
        "microphone",
        "mic"
    )

    fun isSupportedInputType(type: Int, sdkInt: Int): Boolean = when (type) {
        AudioDeviceTypes.TYPE_BUILTIN_MIC,
        AudioDeviceTypes.TYPE_WIRED_HEADSET,
        AudioDeviceTypes.TYPE_USB_DEVICE,
        AudioDeviceTypes.TYPE_USB_HEADSET,
        AudioDeviceTypes.TYPE_BLUETOOTH_SCO -> true
        AudioDeviceTypes.TYPE_BLE_HEADSET -> sdkInt >= AudioDeviceTypes.API_ANDROID_12
        else -> false
    }

    fun isBluetoothType(type: Int, sdkInt: Int): Boolean =
        type == AudioDeviceTypes.TYPE_BLUETOOTH_SCO ||
            (sdkInt >= AudioDeviceTypes.API_ANDROID_12 && type == AudioDeviceTypes.TYPE_BLE_HEADSET)

    fun normalizeAddress(raw: String?): String {
        val cleaned = raw.orEmpty().replace("\u0000", "").trim()
        if (cleaned.isEmpty()) return ""
        val lower = cleaned.lowercase(Locale.ROOT)
        if (lower in PLACEHOLDER_ADDRESSES) return ""
        return if (BLUETOOTH_MAC.matches(cleaned)) cleaned.uppercase(Locale.ROOT) else cleaned
    }

    fun normalizeProductName(raw: String?): String =
        raw.orEmpty().replace("\u0000", "").trim().replace(WHITESPACE, " ")

    fun isGenericOrModelName(
        cleanedName: String,
        buildModel: String,
        buildDevice: String,
        buildProduct: String
    ): Boolean {
        if (cleanedName.isBlank()) return true
        val lower = cleanedName.lowercase(Locale.ROOT)
        if (lower in GENERIC_PRODUCT_NAMES) return true
        if (buildModel.isNotBlank() && cleanedName.equals(buildModel.trim(), ignoreCase = true)) return true
        if (buildDevice.isNotBlank() && cleanedName.equals(buildDevice.trim(), ignoreCase = true)) return true
        if (buildProduct.isNotBlank() && cleanedName.equals(buildProduct.trim(), ignoreCase = true)) return true
        return false
    }

    fun parseBuiltInPosition(rawAddress: String): BuiltInMicPosition {
        val norm = rawAddress.replace("\u0000", "").trim().lowercase(Locale.ROOT)
            .replace(ADDRESS_PREFIX, "")
        return when {
            norm.isEmpty() -> BuiltInMicPosition.UNKNOWN
            norm == "bottom" || norm == "main" || norm == "primary" || norm == "handset" ||
                norm.contains("bottom") -> BuiltInMicPosition.BOTTOM
            norm == "back" || norm == "rear" || norm == "camcorder" ||
                norm.contains("back") || norm.contains("rear") -> BuiltInMicPosition.BACK
            norm == "top" || norm == "secondary" || norm == "earpiece" ||
                norm.contains("top") -> BuiltInMicPosition.TOP
            norm == "front" || norm == "display" ||
                norm.contains("front") -> BuiltInMicPosition.FRONT
            norm == "left" || norm.contains("left") -> BuiltInMicPosition.LEFT
            norm == "right" || norm.contains("right") -> BuiltInMicPosition.RIGHT
            else -> BuiltInMicPosition.UNKNOWN
        }
    }

    /**
     * Filters, deduplicates, names, and deterministically sorts raw input devices.
     */
    fun classifyDevices(
        rawDevices: List<RawAudioInputDevice>,
        sdkInt: Int = AudioDeviceTypes.API_ANDROID_12,
        buildModel: String = "",
        buildDevice: String = "",
        buildProduct: String = "",
        preferBleOverSco: Boolean = true
    ): List<AudioInputDevice> {
        val supported = rawDevices.filter { it.isSource && isSupportedInputType(it.type, sdkInt) }
        val deduped = deduplicate(supported, sdkInt, preferBleOverSco)

        val builtInCount = deduped.count { it.primary.type == AudioDeviceTypes.TYPE_BUILTIN_MIC }

        data class Draft(
            val primary: RawAudioInputDevice,
            val aliasIds: Set<Int>,
            val category: AudioInputCategory,
            val baseName: String,
            val detailLabel: String,
            val subRank: Int
        )

        val drafts = deduped.map { group ->
            val dev = group.primary
            val cleanedName = normalizeProductName(dev.productName)
            val usableName = cleanedName.takeUnless {
                isGenericOrModelName(it, buildModel, buildDevice, buildProduct)
            }

            when (dev.type) {
                AudioDeviceTypes.TYPE_BUILTIN_MIC -> {
                    val pos = parseBuiltInPosition(dev.address)
                    val label = if (builtInCount <= 1 || pos.labelSuffix == null) {
                        "Built-in mic"
                    } else {
                        "Built-in mic (${pos.labelSuffix})"
                    }
                    val detail = if (builtInCount <= 1) "Internal microphone" else pos.subtitle
                    Draft(
                        primary = dev,
                        aliasIds = group.aliasIds,
                        category = AudioInputCategory.BUILTIN_MIC,
                        baseName = label,
                        detailLabel = detail,
                        subRank = pos.sortOrder
                    )
                }

                AudioDeviceTypes.TYPE_USB_DEVICE -> Draft(
                    primary = dev,
                    aliasIds = group.aliasIds,
                    category = AudioInputCategory.USB_MIC,
                    baseName = usableName ?: "USB microphone",
                    detailLabel = "USB audio",
                    subRank = 0
                )

                AudioDeviceTypes.TYPE_USB_HEADSET -> Draft(
                    primary = dev,
                    aliasIds = group.aliasIds,
                    category = AudioInputCategory.USB_HEADSET,
                    baseName = usableName ?: "USB headset",
                    detailLabel = "USB headset",
                    subRank = 0
                )

                AudioDeviceTypes.TYPE_WIRED_HEADSET -> Draft(
                    primary = dev,
                    aliasIds = group.aliasIds,
                    category = AudioInputCategory.WIRED_HEADSET,
                    baseName = usableName ?: "Wired headset",
                    detailLabel = if (usableName != null) "Wired headset" else "3.5 mm jack",
                    subRank = 0
                )

                AudioDeviceTypes.TYPE_BLE_HEADSET -> Draft(
                    primary = dev,
                    aliasIds = group.aliasIds,
                    category = AudioInputCategory.BLUETOOTH_LE,
                    baseName = usableName ?: "Bluetooth LE headset",
                    detailLabel = "Bluetooth LE Audio",
                    subRank = 0
                )

                else -> Draft( // TYPE_BLUETOOTH_SCO
                    primary = dev,
                    aliasIds = group.aliasIds,
                    category = AudioInputCategory.BLUETOOTH_SCO,
                    baseName = usableName ?: "Bluetooth headset",
                    detailLabel = "Bluetooth classic audio (SCO)",
                    subRank = 1
                )
            }
        }

        val sorted = drafts.sortedWith(
            compareBy<Draft> { it.category.sortOrder }
                .thenBy { it.subRank }
                .thenBy { it.baseName.lowercase(Locale.ROOT) }
                .thenBy { it.primary.id }
        )

        val nameCounts = sorted.groupingBy { it.baseName.lowercase(Locale.ROOT) }.eachCount()
        val seenCounts = HashMap<String, Int>()

        return sorted.map { draft ->
            val key = draft.baseName.lowercase(Locale.ROOT)
            val total = nameCounts[key] ?: 1
            val finalName = if (total > 1) {
                val index = (seenCounts[key] ?: 0) + 1
                seenCounts[key] = index
                "${draft.baseName} $index"
            } else {
                draft.baseName
            }
            val normAddr = normalizeAddress(draft.primary.address)
            val normProduct = normalizeProductName(draft.primary.productName)
            AudioInputDevice(
                id = draft.primary.id,
                aliasIds = draft.aliasIds,
                deviceType = draft.primary.type,
                category = draft.category,
                displayName = finalName,
                detailLabel = draft.detailLabel,
                descriptor = SavedMicDescriptor(
                    deviceType = draft.primary.type,
                    address = normAddr,
                    productName = normProduct,
                    displayName = finalName
                )
            )
        }
    }

    private data class DedupedDevice(
        val primary: RawAudioInputDevice,
        val aliasIds: Set<Int>
    )

    private fun deduplicate(
        devices: List<RawAudioInputDevice>,
        sdkInt: Int,
        preferBleOverSco: Boolean
    ): List<DedupedDevice> {
        val result = ArrayList<DedupedDevice>(devices.size)
        val builtInByAddress = LinkedHashMap<String, MutableList<RawAudioInputDevice>>()
        val btGroups = LinkedHashMap<String, MutableList<RawAudioInputDevice>>()

        for (dev in devices.sortedBy { it.id }) {
            when {
                dev.type == AudioDeviceTypes.TYPE_BUILTIN_MIC -> {
                    val normAddr = normalizeAddress(dev.address).lowercase(Locale.ROOT)
                    if (normAddr.isEmpty()) {
                        result += DedupedDevice(dev, setOf(dev.id))
                    } else {
                        builtInByAddress.getOrPut(normAddr) { mutableListOf() }.add(dev)
                    }
                }
                isBluetoothType(dev.type, sdkInt) -> {
                    val normAddr = normalizeAddress(dev.address)
                    val normName = normalizeProductName(dev.productName).lowercase(Locale.ROOT)
                    val groupKey = when {
                        normAddr.isNotEmpty() -> "addr:$normAddr"
                        normName.isNotEmpty() -> "name:$normName"
                        else -> "id:${dev.id}"
                    }
                    btGroups.getOrPut(groupKey) { mutableListOf() }.add(dev)
                }
                else -> result += DedupedDevice(dev, setOf(dev.id))
            }
        }

        for ((_, group) in builtInByAddress) {
            result += DedupedDevice(
                primary = group.first(),
                aliasIds = group.map { it.id }.toSet()
            )
        }

        for ((_, group) in btGroups) {
            val winner = if (group.size == 1) {
                group.first()
            } else {
                group.sortedWith(
                    compareBy<RawAudioInputDevice> { dev ->
                        val isBle = sdkInt >= AudioDeviceTypes.API_ANDROID_12 &&
                            dev.type == AudioDeviceTypes.TYPE_BLE_HEADSET
                        if (preferBleOverSco) (if (isBle) 0 else 1) else (if (isBle) 1 else 0)
                    }.thenBy { it.id }
                ).first()
            }
            result += DedupedDevice(
                primary = winner,
                aliasIds = group.map { it.id }.toSet()
            )
        }

        return result
    }
}
