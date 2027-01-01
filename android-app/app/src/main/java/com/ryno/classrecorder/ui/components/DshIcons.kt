package com.ryno.classrecorder.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** Mist’s 24dp, tint-aware icon family. Secondary shapes inherit the current icon color at 45% opacity. */
object DshIcons {
    private val blackFill = SolidColor(Color.Black)

    private data class Mark(val path: String, val alpha: Float = 1f, val stroke: Float = 0f)

    private fun mist(name: String, vararg marks: Mark, mirror: Boolean = false): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f, autoMirror = mirror).apply {
            for (mark in marks) {
                addPath(
                    pathData = addPathNodes(mark.path),
                    pathFillType = PathFillType.EvenOdd,
                    fill = if (mark.stroke == 0f) blackFill else null,
                    fillAlpha = mark.alpha,
                    stroke = if (mark.stroke != 0f) blackFill else null,
                    strokeAlpha = mark.alpha,
                    strokeLineWidth = mark.stroke,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round
                )
            }
        }.build()

    val Add: ImageVector by lazy { mist("Add",
        Mark("M12 3.5h0a1.5 1.5 0 0 1 1.5 1.5v14a1.5 1.5 0 0 1 -1.5 1.5h0a1.5 1.5 0 0 1 -1.5 -1.5v-14a1.5 1.5 0 0 1 1.5 -1.5z", 0.45f),
        Mark("M5 10.5h14a1.5 1.5 0 0 1 1.5 1.5v0a1.5 1.5 0 0 1 -1.5 1.5h-14a1.5 1.5 0 0 1 -1.5 -1.5v0a1.5 1.5 0 0 1 1.5 -1.5z")
    ) }
    val ArrowBack: ImageVector by lazy { mist("ArrowBack",
        Mark("M11 5.500L4.500 12l6.500 6.500M5 12h14.500", 1f, 2.5f), mirror = true
    ) }
    val AutoAwesome: ImageVector by lazy { mist("AutoAwesome",
        Mark("M10 4.500c.9 4.700 2.800 6.600 7.500 7.500-4.700.9-6.600 2.800-7.500 7.500-.9-4.700-2.800-6.600-7.500-7.500 4.700-.9 6.600-2.800 7.500-7.500z"),
        Mark("M18.500 2c.4 2.200 1.300 3.100 3.500 3.500-2.200.4-3.100 1.300-3.500 3.500-.4-2.200-1.300-3.100-3.500-3.500 2.200-.4 3.100-1.300 3.500-3.500zM18.500 15c.4 2.200 1.300 3.100 3.500 3.500-2.200.4-3.100 1.300-3.500 3.500-.4-2.200-1.300-3.100-3.500-3.500 2.200-.4 3.100-1.300 3.500-3.500z", 0.45f)
    ) }
    val Bluetooth: ImageVector by lazy { mist("Bluetooth",
        Mark("M11.5 2.5 18 8l-6.5 5", 0.45f, 2.4f),
        Mark("M7 6.5 17.7 16l-6.2 5V2.5M7 17.5 16.8 9", 1f, 2.4f)
    ) }
    val CalendarMonth: ImageVector by lazy { mist("CalendarMonth",
        Mark("M3 10h18v8.500a2.500 2.500 0 0 1-2.500 2.500h-13A2.500 2.500 0 0 1 3 18.500z", 0.45f),
        Mark("M5.500 3.500h13A2.500 2.500 0 0 1 21 6v2.200H3V6a2.500 2.500 0 0 1 2.500-2.500z"),
        Mark("M14 13h2.4a1.3 1.3 0 0 1 1.3 1.3v2.4a1.3 1.3 0 0 1 -1.3 1.3h-2.4a1.3 1.3 0 0 1 -1.3 -1.3v-2.4a1.3 1.3 0 0 1 1.3 -1.3z")
    ) }
    val CallMerge: ImageVector by lazy { mist("CallMerge",
        Mark("M4.5 3h4.2a2 2 0 0 1 2 2v3.5a2 2 0 0 1 -2 2h-4.2a2 2 0 0 1 -2 -2v-3.5a2 2 0 0 1 2 -2z", 0.45f),
        Mark("M15.3 3h4.2a2 2 0 0 1 2 2v3.5a2 2 0 0 1 -2 2h-4.2a2 2 0 0 1 -2 -2v-3.5a2 2 0 0 1 2 -2z", 0.45f),
        Mark("M7 13.5h10a2 2 0 0 1 2 2v3.5a2 2 0 0 1 -2 2h-10a2 2 0 0 1 -2 -2v-3.5a2 2 0 0 1 2 -2z")
    ) }
    val Check: ImageVector by lazy { mist("Check",
        Mark("M5 12.500l4.700 4.700L19 7.500", 1f, 2.5f)
    ) }
    val Checklist: ImageVector by lazy { mist("Checklist",
        Mark("M11 6h9M11 12h9M11 18h9", 0.45f, 2.6f),
        Mark("M3.5 6l1.3 1.3L7.1 5M3.5 12l1.3 1.3L7.1 11M3.5 18l1.3 1.3L7.1 17", 1f, 2.1f)
    ) }
    val ChevronRight: ImageVector by lazy { mist("ChevronRight",
        Mark("M9.500 6.500L15 12l-5.500 5.500", 1f, 2.5f), mirror = true
    ) }
    val Close: ImageVector by lazy { mist("Close",
        Mark("M6 6l12 12M18 6L6 18", 1f, 2.5f)
    ) }
    val ContentCopy: ImageVector by lazy { mist("ContentCopy",
        Mark("M11.3 8.5h6.9a2.8 2.8 0 0 1 2.8 2.8v6.9a2.8 2.8 0 0 1 -2.8 2.8h-6.9a2.8 2.8 0 0 1 -2.8 -2.8v-6.9a2.8 2.8 0 0 1 2.8 -2.8z"),
        Mark("M5.800 3h7.400A2.800 2.800 0 0 1 16 5.800V7H9.800A2.800 2.800 0 0 0 7 9.800V16H5.800A2.800 2.800 0 0 1 3 13.200V5.800A2.800 2.800 0 0 1 5.800 3z", 0.45f)
    ) }
    val DeleteOutline: ImageVector by lazy { mist("DeleteOutline",
        Mark("M5 9.500h14l-.9 10a2.500 2.500 0 0 1-2.500 2.300H8.400a2.500 2.500 0 0 1-2.500-2.300z", 0.45f),
        Mark("M9.500 2.500h5A1.500 1.500 0 0 1 16 4v.8h3.300a1.500 1.500 0 0 1 0 3H4.700a1.500 1.500 0 0 1 0-3H8V4a1.500 1.500 0 0 1 1.500-1.500z")
    ) }
    val EditNote: ImageVector by lazy { mist("EditNote",
        Mark("M5.500 3h13A2.500 2.500 0 0 1 21 5.500v5.200l-7.700 7.700-.6 2.600H5.500A2.500 2.500 0 0 1 3 18.500v-13A2.500 2.500 0 0 1 5.500 3z", 0.45f),
        Mark("M7.45 7h7.2a1.15 1.15 0 0 1 1.15 1.15v0a1.15 1.15 0 0 1 -1.15 1.15h-7.2a1.15 1.15 0 0 1 -1.15 -1.15v0a1.15 1.15 0 0 1 1.15 -1.15z"),
        Mark("M7.45 11.2h3.7a1.15 1.15 0 0 1 1.15 1.15v0a1.15 1.15 0 0 1 -1.15 1.15h-3.7a1.15 1.15 0 0 1 -1.15 -1.15v0a1.15 1.15 0 0 1 1.15 -1.15z"),
        Mark("M20.300 13.200a1.500 1.500 0 0 1 2.100 2.100L17 20.700l-3 .8.8-3z")
    ) }
    val EventAvailable: ImageVector by lazy { mist("EventAvailable",
        Mark("M3 10h18v8.500a2.500 2.500 0 0 1-2.500 2.500h-13A2.500 2.500 0 0 1 3 18.500z", 0.45f),
        Mark("M5.500 3.500h13A2.500 2.500 0 0 1 21 6v2.200H3V6a2.500 2.500 0 0 1 2.500-2.500z"),
        Mark("M8.700 15.300l2.300 2.300 4.300-4.300", 1f, 2.5f)
    ) }
    val ExpandLess: ImageVector by lazy { mist("ExpandLess",
        Mark("M6.500 14.500L12 9l5.500 5.500", 1f, 2.5f)
    ) }
    val ExpandMore: ImageVector by lazy { mist("ExpandMore",
        Mark("M6.500 9.500L12 15l5.500-5.500", 1f, 2.5f)
    ) }
    val FolderZip: ImageVector by lazy { mist("FolderZip",
        Mark("M2 6a2 2 0 0 1 2-2h5l3 3h8a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2z", 0.45f),
        Mark("M8 8h2v2H8zM10 10h2v2h-2zM8 12h2v2H8zM10 14h2v2h-2zM8.6 16.2h3v2.2h-3z")
    ) }
    val Forward10: ImageVector by lazy { mist("Forward10",
        Mark("M11.5 4.7a8.3 8.3 0 1 0 8 6", 0.45f, 2.5f),
        Mark("M11 1.5v6.4a.8.8 0 0 0 1.3.6L16 5.4a.9.9 0 0 0 0-1.4L12.3.9a.8.8 0 0 0-1.3.6z"),
        Mark("M7 11l2.1-1.2h1.1V17H8.8v-5.5l-1.2.6z M14 9.8c-1.8 0-2.7 1.4-2.7 3.7s.9 3.7 2.7 3.7 2.7-1.4 2.7-3.7-.9-3.7-2.7-3.7z M14 11c.8 0 1.2.8 1.2 2.5S14.8 16 14 16s-1.2-.8-1.2-2.5S13.2 11 14 11z")
    ) }
    val GraphicEq: ImageVector by lazy { mist("GraphicEq",
        Mark("M4.2 9h0a1.7 1.7 0 0 1 1.7 1.7v2.6a1.7 1.7 0 0 1 -1.7 1.7h0a1.7 1.7 0 0 1 -1.7 -1.7v-2.6a1.7 1.7 0 0 1 1.7 -1.7z", 0.45f),
        Mark("M8.1 5.5h0a1.7 1.7 0 0 1 1.7 1.7v9.6a1.7 1.7 0 0 1 -1.7 1.7h0a1.7 1.7 0 0 1 -1.7 -1.7v-9.6a1.7 1.7 0 0 1 1.7 -1.7z"),
        Mark("M12 2.5h0a1.7 1.7 0 0 1 1.7 1.7v15.6a1.7 1.7 0 0 1 -1.7 1.7h0a1.7 1.7 0 0 1 -1.7 -1.7v-15.6a1.7 1.7 0 0 1 1.7 -1.7z", 0.45f),
        Mark("M15.9 6.5h0a1.7 1.7 0 0 1 1.7 1.7v7.6a1.7 1.7 0 0 1 -1.7 1.7h0a1.7 1.7 0 0 1 -1.7 -1.7v-7.6a1.7 1.7 0 0 1 1.7 -1.7z"),
        Mark("M19.8 9.5h0a1.7 1.7 0 0 1 1.7 1.7v1.6a1.7 1.7 0 0 1 -1.7 1.7h0a1.7 1.7 0 0 1 -1.7 -1.7v-1.6a1.7 1.7 0 0 1 1.7 -1.7z", 0.45f)
    ) }
    val HeadsetMic: ImageVector by lazy { mist("HeadsetMic",
        Mark("M4 12v-1a8 8 0 0 1 16 0v5a5 5 0 0 1-5 5h-3", 0.45f, 2.6f),
        Mark("M4.5 10h1.4a2 2 0 0 1 2 2v3.7a2 2 0 0 1-2 2H4.5a2 2 0 0 1-2-2v-3.7a2 2 0 0 1 2-2zM18.1 10h1.4a2 2 0 0 1 2 2v3.7a2 2 0 0 1-2 2h-1.4a2 2 0 0 1-2-2v-3.7a2 2 0 0 1 2-2z")
    ) }
    val Hub: ImageVector by lazy { mist("Hub",
        Mark("M5 6.5 12 12l7-5.5M12 12v7.5", 0.45f, 2.5f),
        Mark("M2 6a3 3 0 1 0 6 0 3 3 0 1 0-6 0zM16 6a3 3 0 1 0 6 0 3 3 0 1 0-6 0zM9 19a3 3 0 1 0 6 0 3 3 0 1 0-6 0zM9.5 12a2.5 2.5 0 1 0 5 0 2.5 2.5 0 1 0-5 0z")
    ) }
    val Link: ImageVector by lazy { mist("Link",
        Mark("M9 7H7a5 5 0 0 0 0 10h2M15 7h2a5 5 0 0 1 0 10h-2", 0.45f, 2.8f),
        Mark("M8 12h8", 1f, 2.8f)
    ) }
    val Mic: ImageVector by lazy { mist("Mic",
        Mark("M12 2h0a4 4 0 0 1 4 4v4.5a4 4 0 0 1 -4 4h0a4 4 0 0 1 -4 -4v-4.5a4 4 0 0 1 4 -4z"),
        Mark("M4 10.500h2.600a5.400 5.400 0 0 0 10.800 0H20a8 8 0 0 1-6.700 7.900V22h-2.600v-3.600A8 8 0 0 1 4 10.500z", 0.45f)
    ) }
    val MicOff: ImageVector by lazy { mist("MicOff",
        Mark("M12 2h0a4 4 0 0 1 4 4v4.5a4 4 0 0 1 -4 4h0a4 4 0 0 1 -4 -4v-4.5a4 4 0 0 1 4 -4z", 0.45f),
        Mark("M4 10.500h2.600a5.400 5.400 0 0 0 10.800 0H20a8 8 0 0 1-6.700 7.900V22h-2.600v-3.600A8 8 0 0 1 4 10.500z", 0.45f),
        Mark("M4 3.500l16 17", 1f, 2.5f)
    ) }
    val Pause: ImageVector by lazy { mist("Pause",
        Mark("M7.3 4h1.2a1.8 1.8 0 0 1 1.8 1.8v12.4a1.8 1.8 0 0 1 -1.8 1.8h-1.2a1.8 1.8 0 0 1 -1.8 -1.8v-12.4a1.8 1.8 0 0 1 1.8 -1.8z"),
        Mark("M15.5 4h1.2a1.8 1.8 0 0 1 1.8 1.8v12.4a1.8 1.8 0 0 1 -1.8 1.8h-1.2a1.8 1.8 0 0 1 -1.8 -1.8v-12.4a1.8 1.8 0 0 1 1.8 -1.8z")
    ) }
    val PlayArrow: ImageVector by lazy { mist("PlayArrow",
        Mark("M7 5.200v13.600a1.300 1.300 0 0 0 2 1.100l10.600-6.800a1.300 1.300 0 0 0 0-2.200L9 4.100a1.300 1.300 0 0 0-2 1.100z")
    ) }
    val RadioButtonUnchecked: ImageVector by lazy { mist("RadioButtonUnchecked",
        Mark("M12 3.5a8.5 8.5 0 1 0 0 17 8.5 8.5 0 1 0 0-17z", 1f, 2.5f)
    ) }
    val Refresh: ImageVector by lazy { mist("Refresh",
        Mark("M19.500 12a7.500 7.500 0 1 1-2.600-5.700", 0.45f, 2.5f),
        Mark("M20.500 2.900v5.600a1 1 0 0 1-1 1h-5.600a.7.7 0 0 1-.5-1.200l5.900-5.900a.7.7 0 0 1 1.200.5z")
    ) }
    val Replay5: ImageVector by lazy { mist("Replay5",
        Mark("M12.5 4.7a8.3 8.3 0 1 1-8 6", 0.45f, 2.5f),
        Mark("M13 1.5v6.4a.8.8 0 0 1-1.3.6L8 5.4a.9.9 0 0 1 0-1.4l3.7-3.1A.8.8 0 0 1 13 1.5z"),
        Mark("M10.5 10h4.3v1.3h-3l-.1 1.2c1.9-.5 3.3.4 3.3 2.1 0 1.5-1.1 2.5-2.7 2.5-1.2 0-2.1-.5-2.6-1.3l1.1-.7c.4.5.9.8 1.5.8.9 0 1.3-.4 1.3-1.1 0-1-.9-1.3-2.2-.8l-1.2-.6z")
    ) }
    val RestartAlt: ImageVector by lazy { mist("RestartAlt",
        Mark("M12 5a7.5 7.5 0 1 1-7.4 8.4", 0.45f, 2.6f),
        Mark("M12.5 2.3v6.4a.8.8 0 0 1-1.3.6l-4.1-3.2a.8.8 0 0 1 0-1.3l4.1-3.1a.8.8 0 0 1 1.3.6z")
    ) }
    val Save: ImageVector by lazy { mist("Save",
        Mark("M5.5 3h10.8l4.7 4.8v10.7a2.5 2.5 0 0 1-2.5 2.5h-13A2.5 2.5 0 0 1 3 18.5v-13A2.5 2.5 0 0 1 5.5 3z", 0.45f),
        Mark("M7 3h7v5H7zM9 15a3 3 0 1 0 6 0 3 3 0 1 0-6 0z")
    ) }
    val School: ImageVector by lazy { mist("School",
        Mark("M5 12.2l7 3.5 7-3.5v4.1c-1.4 1.6-4.4 3.3-7 4-2.5-.8-5.4-2.3-7-4z", 0.45f),
        Mark("M2.2 8.5l9.2-4.7a1.3 1.3 0 0 1 1.2 0l9.2 4.7a.7.7 0 0 1 0 1.2l-9.2 4.7a1.3 1.3 0 0 1-1.2 0L2.2 9.7a.7.7 0 0 1 0-1.2z")
    ) }
    val Search: ImageVector by lazy { mist("Search",
        Mark("M3 10.5a7.5 7.5 0 1 0 15 0a7.5 7.5 0 1 0 -15 0z", 0.45f),
        Mark("M6.7 10.5a3.8 3.8 0 1 0 7.6 0a3.8 3.8 0 1 0 -7.6 0z"),
        Mark("M16.800 16.800l3.700 3.700", 1f, 3.4f)
    ) }
    val SearchOff: ImageVector by lazy { mist("SearchOff",
        Mark("M3 10.5a7.5 7.5 0 1 0 15 0a7.5 7.5 0 1 0 -15 0z", 0.45f),
        Mark("M8.300 8.300l4.400 4.400M12.700 8.300l-4.400 4.400", 1f, 2.5f),
        Mark("M16.800 16.800l3.700 3.700", 1f, 3.4f)
    ) }
    val Settings: ImageVector by lazy { mist("Settings",
        Mark("M4.3 5.2h15.4a1.8 1.8 0 0 1 1.8 1.8v0a1.8 1.8 0 0 1 -1.8 1.8h-15.4a1.8 1.8 0 0 1 -1.8 -1.8v0a1.8 1.8 0 0 1 1.8 -1.8z", 0.45f),
        Mark("M4.3 15.2h15.4a1.8 1.8 0 0 1 1.8 1.8v0a1.8 1.8 0 0 1 -1.8 1.8h-15.4a1.8 1.8 0 0 1 -1.8 -1.8v0a1.8 1.8 0 0 1 1.8 -1.8z", 0.45f),
        Mark("M11.6 7a3.9 3.9 0 1 0 7.8 0a3.9 3.9 0 1 0 -7.8 0z"),
        Mark("M4.6 17a3.9 3.9 0 1 0 7.8 0a3.9 3.9 0 1 0 -7.8 0z")
    ) }
    val Stop: ImageVector by lazy { mist("Stop",
        Mark("M8 5h8a3 3 0 0 1 3 3v8a3 3 0 0 1 -3 3h-8a3 3 0 0 1 -3 -3v-8a3 3 0 0 1 3 -3z")
    ) }
    val Terminal: ImageVector by lazy { mist("Terminal",
        Mark("M4.5 4H20a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V6a2 2 0 0 1 2.5-2z", 0.45f),
        Mark("M6.6 8.6l3.4 3.3-3.4 3.4M13 15h4.5", 1f, 2.3f)
    ) }
    val Usb: ImageVector by lazy { mist("Usb",
        Mark("M12 18V5M12 15 7 12V9M12 12l5-2V7", 0.45f, 2.4f),
        Mark("M12 2l3.3 4.5H8.7zM5 8.5a2 2 0 1 0 4 0 2 2 0 1 0-4 0zM15.2 5h3.6v3.6h-3.6zM9 19a3 3 0 1 0 6 0 3 3 0 1 0-6 0z")
    ) }
    val File: ImageVector by lazy { mist("File",
        Mark("M6.500 2.500H13V7a2.500 2.500 0 0 0 2.500 2.500H20V19a2.500 2.500 0 0 1-2.500 2.500h-11A2.500 2.500 0 0 1 4 19V5a2.500 2.500 0 0 1 2.500-2.500z", 0.45f),
        Mark("M14.500 2.500L20 8h-4a1.500 1.500 0 0 1-1.500-1.500z"),
        Mark("M8.45 12h7.1a1.15 1.15 0 0 1 1.15 1.15v0a1.15 1.15 0 0 1 -1.15 1.15h-7.1a1.15 1.15 0 0 1 -1.15 -1.15v0a1.15 1.15 0 0 1 1.15 -1.15z"),
        Mark("M8.45 16h3.7a1.15 1.15 0 0 1 1.15 1.15v0a1.15 1.15 0 0 1 -1.15 1.15h-3.7a1.15 1.15 0 0 1 -1.15 -1.15v0a1.15 1.15 0 0 1 1.15 -1.15z")
    ) }
    val Palette: ImageVector by lazy { mist("Palette",
        Mark("M12 2.500c0 0 7.500 7 7.500 12a7.500 7.500 0 0 1-15 0c0-5 7.500-12 7.500-12z", 0.45f),
        Mark("M12 2.500c0 0 7.500 7 7.500 12A7.500 7.500 0 0 1 12 22z")
    ) }
    val Update: ImageVector by lazy { mist("Update",
        Mark("M5.5 17.2h13a2 2 0 0 1 2 2v0a2 2 0 0 1 -2 2h-13a2 2 0 0 1 -2 -2v0a2 2 0 0 1 2 -2z", 0.45f),
        Mark("M9.800 3.800A1.300 1.300 0 0 1 11.100 2.500h1.800a1.300 1.300 0 0 1 1.300 1.300V8h3a.9.9 0 0 1 .65 1.500l-5.200 5.500a.9.9 0 0 1-1.300 0L6.150 9.500A.9.9 0 0 1 6.800 8h3z")
    ) }
    val Export: ImageVector by lazy { mist("Export",
        Mark("M5.5 17.2h13a2 2 0 0 1 2 2v0a2 2 0 0 1 -2 2h-13a2 2 0 0 1 -2 -2v0a2 2 0 0 1 2 -2z", 0.45f),
        Mark("M9.800 13.700a1.300 1.300 0 0 0 1.300 1.300h1.800a1.300 1.300 0 0 0 1.300-1.300V9.500h3a.9.9 0 0 0 .65-1.500l-5.200-5.500a.9.9 0 0 0-1.300 0L6.150 8A.9.9 0 0 0 6.800 9.500h3z")
    ) }
    val Bookmark: ImageVector by lazy { mist("Bookmark",
        Mark("M7.500 2.500h9A2.500 2.500 0 0 1 19 5v15.500a1 1 0 0 1-1.600.8L12 17.500V2.500z", 0.45f),
        Mark("M7.500 2.500H12v15l-5.400 3.800a1 1 0 0 1-1.600-.8V5a2.500 2.500 0 0 1 2.500-2.500z")
    ) }
    val Image: ImageVector by lazy { mist("Image",
        Mark("M5.5 4h13a3 3 0 0 1 3 3v10a3 3 0 0 1 -3 3h-13a3 3 0 0 1 -3 -3v-10a3 3 0 0 1 3 -3z", 0.45f),
        Mark("M6 9a2 2 0 1 0 4 0a2 2 0 1 0 -4 0z"),
        Mark("M5 17.500l4.300-4.300a1 1 0 0 1 1.400 0l1.600 1.600 3.500-3.800a1 1 0 0 1 1.500 0l2.700 3v3.500z")
    ) }
    val More: ImageVector by lazy { mist("More",
        Mark("M9.8 5a2.2 2.2 0 1 0 4.4 0a2.2 2.2 0 1 0 -4.4 0z"),
        Mark("M9.8 12a2.2 2.2 0 1 0 4.4 0a2.2 2.2 0 1 0 -4.4 0z", 0.60f),
        Mark("M9.8 19a2.2 2.2 0 1 0 4.4 0a2.2 2.2 0 1 0 -4.4 0z")
    ) }
    val ArrowFwd: ImageVector by lazy { mist("ArrowFwd",
        Mark("M13 5.500l6.500 6.500-6.500 6.500M19 12H4.500", 1f, 2.5f), mirror = true
    ) }
    val Folder: ImageVector by lazy { mist("Folder",
        Mark("M2 6a2 2 0 0 1 2-2h5l3 3h8a2 2 0 0 1 2 2v2H2z", 0.45f),
        Mark("M2 10h20l-1 8a3 3 0 0 1-3 2H6a3 3 0 0 1-3-2z")
    ) }
    val Book: ImageVector by lazy { mist("Book",
        Mark("M3 4.5C6 3.5 9 4 11 5.5v15c-2-1.6-5-2.2-8-1.2z", 0.45f),
        Mark("M13 5.5c2-1.5 5-2 8-1v14.8c-3-1-6-.4-8 1.2z")
    ) }
    val Clock: ImageVector by lazy { mist("Clock",
        Mark("M2.5 12a9.5 9.5 0 1 0 19 0a9.5 9.5 0 1 0 -19 0z", 0.45f),
        Mark("M12 6.7v5.7l3.7 2.2", 1f, 2.5f)
    ) }
    val DragHandle: ImageVector by lazy { mist("DragHandle",
        Mark("M7.4 8h9.2a1.4 1.4 0 0 1 1.4 1.4v0a1.4 1.4 0 0 1 -1.4 1.4h-9.2a1.4 1.4 0 0 1 -1.4 -1.4v0a1.4 1.4 0 0 1 1.4 -1.4z"),
        Mark("M7.4 13.2h9.2a1.4 1.4 0 0 1 1.4 1.4v0a1.4 1.4 0 0 1 -1.4 1.4h-9.2a1.4 1.4 0 0 1 -1.4 -1.4v0a1.4 1.4 0 0 1 1.4 -1.4z", 0.45f)
    ) }

    val Today: ImageVector get() = CalendarMonth
    val Calendar: ImageVector get() = CalendarMonth
    val Recordings: ImageVector get() = GraphicEq
    val MoreVertical: ImageVector get() = More
    val SkipBack: ImageVector get() = Replay5
    val SkipForward: ImageVector get() = Forward10
    val Edit: ImageVector get() = EditNote
    val Trash: ImageVector get() = DeleteOutline
    val Combine: ImageVector get() = CallMerge
}
