package com.ryno.classrecorder.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Pure geometry/text representation: OCR and private bitmap stay on-device. */
internal data class TimetableTextBox(
    val text: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val x get() = (left + right) / 2.0
    val y get() = (top + bottom) / 2.0
}

internal data class ScreenshotClassCandidate(
    val day: Int,
    val start: String,
    val end: String,
    val name: String,
    val room: String,
    val teacher: String,
    val recognizedText: String,
    val note: String = "Times are estimates. Check start and end times."
)

internal data class ScreenshotTimetableScan(
    val classes: List<ScreenshotClassCandidate>,
    val weekSpecific: Boolean,
    val issue: String? = null
)

/** Half-open raster bounds. No text is required to detect or identify a card. */
internal data class TimetableCardRegion(
    val day: Int, val start: String, val end: String,
    val left: Int, val top: Int, val right: Int, val bottom: Int, val note: String
)

internal data class TimetableGeometry(
    val cards: List<TimetableCardRegion>, val weekSpecific: Boolean, val issue: String? = null
)

/**
 * Detect the observed UniGent weekly grid from weekday/hour OCR anchors and
 * the dominant colored card pixels. No school-specific period schedule,
 * screenshot crop, or guessed course duration is imposed.
 */
internal object UniGentGridParser {
    private const val MAX_CARDS = 128
    private data class Anchor(val value: Int, val pos: Double)
    private data class Fit(val baseline: Double, val step: Double, val inliers: List<Anchor>) {
        fun at(value: Int) = baseline + value * step
    }
    private data class Grid(val days: Int, val x: Fit, val y: Fit, val top: Int, val bottom: Int)
    private data class Card(val day: Int, val left: Double, val right: Double, val top: Int, val bottom: Int)

    fun parse(
        width: Int,
        height: Int,
        lines: List<TimetableTextBox>,
        tokens: List<TimetableTextBox>,
        symbolAnchors: List<TimetableTextBox> = emptyList(),
        pixel: (Int, Int) -> Int
    ): ScreenshotTimetableScan {
        val geometry = detectGeometry(width, height, lines, tokens, symbolAnchors, pixel)
        return ScreenshotTimetableScan(geometry.cards.map { candidate(it, lines, tokens) },
            geometry.weekSpecific, geometry.issue)
    }

    fun detectGeometry(
        width: Int,
        height: Int,
        lines: List<TimetableTextBox>,
        tokens: List<TimetableTextBox>,
        symbolAnchors: List<TimetableTextBox> = emptyList(),
        pixel: (Int, Int) -> Int
    ): TimetableGeometry {
        val weekSpecific = lines.any { Regex("單週|單周|雙週|雙周|奇數週|偶數週|odd week|even week|第\\s*\\d+\\s*[週周]",
            RegexOption.IGNORE_CASE).containsMatchIn(it.text) }
        if (width < 220 || height < 400) return TimetableGeometry(emptyList(), weekSpecific,
            "Choose a full weekly timetable screenshot, including weekdays and the hour labels.")
        val boxes = (lines + tokens + symbolAnchors).distinct().filter { it.right > it.left && it.bottom > it.top }
        val labelGrid = detectGrid(width, height, boxes) ?: return TimetableGeometry(emptyList(), weekSpecific,
            "Couldn't reliably locate the weekday columns and hour labels. Use a full UniGent weekly grid screenshot.")
        val grid = alignHourLines(width, height, labelGrid, pixel)
        val cards = detectCards(width, grid, pixel).take(MAX_CARDS + 1)
        if (cards.isEmpty()) return TimetableGeometry(emptyList(), weekSpecific,
            "Couldn't find any classes. Use a full weekly timetable screenshot.")
        if (cards.size > MAX_CARDS) return TimetableGeometry(emptyList(), weekSpecific,
            "Too many classes found. Use a screenshot of one week.")
        val regions = cards.mapNotNull { card ->
            val start = roundedClock(card.top, grid.y) ?: return@mapNotNull null
            val end = roundedClock(card.bottom, grid.y) ?: return@mapNotNull null
            if (end <= start) return@mapNotNull null
            val note = when {
                card.top <= grid.top + 2 || card.bottom >= grid.bottom - 2 ->
                    "Class may be cut off. Check start and end times."
                card.top < grid.y.at(grid.y.inliers.minOf { it.value }) ->
                    "Start time estimated; the first hour label was unclear. Check both times."
                else -> "Times are estimates. Check start and end times."
            }
            TimetableCardRegion(card.day, start, end,
                card.left.roundToInt().coerceIn(0, width - 1), card.top,
                card.right.roundToInt().coerceIn(1, width), card.bottom, note)
        }
        return TimetableGeometry(regions, weekSpecific,
            if (regions.isEmpty()) "Couldn't read class times from this screenshot." else null)
    }

    private fun weekday(text: String): Int? {
        val value = text.trim().lowercase().replace(" ", "").removeSuffix(".")
        val aliases = listOf(
            setOf("一", "週一", "周一", "星期一", "禮拜一", "mon", "monday"),
            setOf("二", "週二", "周二", "星期二", "禮拜二", "tue", "tues", "tuesday"),
            setOf("三", "週三", "周三", "星期三", "禮拜三", "wed", "wednesday"),
            setOf("四", "週四", "周四", "星期四", "禮拜四", "thu", "thur", "thurs", "thursday"),
            setOf("五", "週五", "周五", "星期五", "禮拜五", "fri", "friday"),
            setOf("六", "週六", "周六", "星期六", "禮拜六", "sat", "saturday"),
            setOf("日", "天", "週日", "周日", "星期日", "星期天", "禮拜日", "sun", "sunday")
        )
        return aliases.indexOfFirst { value in it }.takeIf { it >= 0 }
    }

    private fun hour(text: String): Int? {
        val value = text.trim().replace('：', ':')
        val match = Regex("^(\\d{1,2})(?::00)?$").matchEntire(value) ?: return null
        return match.groupValues[1].toIntOrNull()?.takeIf { it in 0..23 }
    }

    // Fit a positive affine grid to distinct anchors, preferring consensus and
    // refitting from the inliers. Duplicate OCR line/element readings count once.
    private fun fit(anchors: List<Anchor>, minCount: Int, stepMin: Double, stepMax: Double, tolerance: Double): Fit? {
        var best: List<Anchor> = emptyList()
        var bestError = Double.MAX_VALUE
        for (a in anchors) for (b in anchors) {
            val span = b.value - a.value
            if (span < 2) continue
            val step = (b.pos - a.pos) / span
            if (step !in stepMin..stepMax) continue
            val baseline = a.pos - a.value * step
            val points = anchors.groupBy { it.value }.values.mapNotNull { candidates ->
                candidates.minByOrNull { abs(it.pos - baseline - it.value * step) }
                    ?.takeIf { abs(it.pos - baseline - it.value * step) <= tolerance }
            }
            val err = points.sumOf { abs(it.pos - baseline - it.value * step) }
            if (points.size > best.size || (points.size == best.size && err < bestError)) {
                best = points; bestError = err
            }
        }
        if (best.size < minCount) return null
        val meanX = best.map { it.value }.average()
        val meanY = best.map { it.pos }.average()
        val denom = best.sumOf { (it.value - meanX) * (it.value - meanX) }
        if (denom == 0.0) return null
        val step = best.sumOf { (it.value - meanX) * (it.pos - meanY) } / denom
        val baseline = meanY - step * meanX
        if (step !in stepMin..stepMax || best.any { abs(it.pos - baseline - step * it.value) > tolerance }) return null
        return Fit(baseline, step, best)
    }

    private fun detectGrid(width: Int, height: Int, boxes: List<TimetableTextBox>): Grid? {
        val dayBoxes = boxes.mapNotNull { box -> weekday(box.text)?.let { it to box } }
            .filter { it.second.x in width * .07..width * .98 }
        val clusterHeight = max(8.0, height * .012)
        // Locate a weekday header on one horizontal line; reject date or body
        // text that doesn't establish at least three coherent weekday anchors.
        var best: Grid? = null
        var bestCount = 0
        for ((_, center) in dayBoxes.sortedBy { it.second.y }) {
            val near = dayBoxes.filter { abs(it.second.y - center.y) <= clusterHeight }
            val xFit = fit(near.map { Anchor(it.first, it.second.x) }, 3,
                width * .10, width * .24, width * .022) ?: continue
            val left = xFit.at(0) - xFit.step / 2
            val days = (5..7).filter { count ->
                xFit.inliers.all { it.value < count } &&
                    xFit.at(count - 1) + xFit.step / 2 in width * .88..width * 1.025
            }.minByOrNull { abs(xFit.at(it - 1) + xFit.step / 2 - width) } ?: continue
            if (left !in width * .025..width * .24) continue
            val hourAnchors = boxes.mapNotNull { box ->
                hour(box.text)?.takeIf { box.x < left - xFit.step * .02 &&
                    box.y > center.y + clusterHeight }?.let { Anchor(it, box.y) }
            }
            val yFit = fit(hourAnchors, 4, height * .024, height * .17, height * .009) ?: continue
            val first = yFit.inliers.minOf { it.value }
            val last = yFit.inliers.maxOf { it.value }
            if (last - first < 3 || yFit.at(first) <= center.y) continue
            // The first *recognized* hour need not be the first visible one.
            // In real OCR the tiny top hour may be missed, even when the cards
            // and the subsequent hours are clear. Extrapolate at most two hour
            // boundaries using the fitted spacing, but never into the weekday
            // or recognized date heading band above the timetable.
            val weekdayBottom = near.maxOf { it.second.bottom }.toDouble()
            val dateCandidates = boxes.mapNotNull { box ->
                val value = box.text.trim().toIntOrNull() ?: return@mapNotNull null
                val day = ((box.x - xFit.baseline) / xFit.step).roundToInt()
                if (value !in 1..31 || day !in 0 until days ||
                    abs(box.x - xFit.at(day)) > xFit.step * .19 ||
                    box.y <= weekdayBottom || box.y > center.y + yFit.step * .72) null
                else day to box
            }
            val dateBottom = dateCandidates.mapNotNull { (_, box) ->
                val row = dateCandidates.filter { abs(it.second.y - box.y) <= clusterHeight / 2 }
                if (row.map { it.first }.distinct().size >= 3) row.maxOf { it.second.bottom }.toDouble()
                else null
            }.maxOrNull() ?: weekdayBottom
            val headerBottom = max(dateBottom + max(3.0, yFit.step * .08),
                max(weekdayBottom + clusterHeight / 2, center.y + yFit.step * .40))
            val firstVisible = (max(0, first - 2)..first).firstOrNull { hour ->
                yFit.at(hour) > headerBottom
            } ?: first
            val top = max(0, yFit.at(firstVisible).roundToInt())
            val bottom = min(height - 1, yFit.at(min(24, last + 1)).roundToInt())
            if (bottom <= top) continue
            val count = xFit.inliers.size * 10 + yFit.inliers.size
            if (count > bestCount) {
                best = Grid(days, xFit, yFit, top, bottom)
                bestCount = count
            }
        }
        return best
    }

    // Labels sometimes sit just below the beginning of each hour. Only use a
    // raster line if it is a thin edge on BOTH sides and repeats at the same
    // offset over multiple labeled hours. Cards/text/straight vertical rules
    // cannot move a label-only grid in the absence of that evidence.
    private fun alignHourLines(width: Int, height: Int, grid: Grid, pixel: (Int, Int) -> Int): Grid {
        val yFit = grid.y
        val flank = max(2, (yFit.step * .035).roundToInt())
        val radius = (yFit.step * .32).roundToInt()
        val xs = (0 until 49).map { ((it + .5) * width / 49).toInt().coerceIn(0, width - 1) }
        fun luminance(c: Int) = ((c shr 16 and 255) * 3 + (c shr 8 and 255) * 6 + (c and 255)) / 10
        fun fitLines(contrast: Int): Fit? {
            val observed = yFit.inliers.mapNotNull { anchor ->
                val center = yFit.at(anchor.value).roundToInt()
                var bestY = center
                var bestVotes = 0
                for (y in max(flank, center - radius)..min(height - flank - 1, center + radius)) {
                    var dark = 0
                    var bright = 0
                    for (x in xs) {
                        val a = luminance(pixel(x, y - flank))
                        val b = luminance(pixel(x, y))
                        val c = luminance(pixel(x, y + flank))
                        if (b - max(a, c) >= contrast) bright++
                        if (min(a, c) - b >= contrast) dark++
                    }
                    val votes = max(bright, dark)
                    if (votes > bestVotes || votes == bestVotes && abs(y - center) < abs(bestY - center)) {
                        bestVotes = votes; bestY = y
                    }
                }
                if (bestVotes < xs.size / 3) null else Anchor(anchor.value, bestY.toDouble())
            }
            return fit(observed, max(4, (yFit.inliers.size * .55).roundToInt()),
                yFit.step * .975, yFit.step * 1.025, max(2.0, yFit.step * .03))
        }
        val fitted = fitLines(6) ?: fitLines(5) ?: return grid
        // Keep the original set of *read* hour labels for confidence notes.
        val aligned = fitted.copy(inliers = yFit.inliers)
        fun adjusted(pos: Int): Int {
            val hour = (pos - yFit.baseline) / yFit.step
            return (aligned.baseline + hour * aligned.step).roundToInt().coerceIn(0, height - 1)
        }
        return grid.copy(y = aligned, top = adjusted(grid.top), bottom = adjusted(grid.bottom))
    }

    private fun rgb(color: Int) = intArrayOf(color shr 16 and 255, color shr 8 and 255, color and 255)
    private fun distance(a: IntArray, b: IntArray): Int = (0..2).maxOf { abs(a[it] - b[it]) }
    private fun background(width: Int, grid: Grid, pixel: (Int, Int) -> Int): IntArray {
        val left = grid.x.at(0) - grid.x.step / 2
        val x = (left - grid.x.step * .1).roundToInt().coerceIn(0, width - 1)
        val samples = (grid.top until grid.bottom step max(1, (grid.y.step / 13).roundToInt()))
            .map { rgb(pixel(x, it)) }
        return IntArray(3) { channel -> samples.map { it[channel] }.sorted().let { it[it.size / 2] } }
    }

    private fun detectCards(width: Int, grid: Grid, pixel: (Int, Int) -> Int): List<Card> {
        val result = mutableListOf<Card>()
        val bg = background(width, grid, pixel)
        val minHeight = max(8, (grid.y.step * .14).roundToInt())
        val stableRows = max(3, min(7, (grid.y.step * .025).roundToInt()))
        for (day in 0 until grid.days) {
            val center = grid.x.at(day)
            val left = center - grid.x.step / 2
            val right = center + grid.x.step / 2
            // Count all non-background pixels, INCLUDING white lettering and
            // pastel fills. Width coverage, not a modal flat color, distinguishes
            // full-width class cards from floating controls in the timetable.
            val count = (grid.x.step / 3).roundToInt().coerceIn(28, 96)
            val xs = (0 until count).map { i ->
                (left + (.045 + .91 * i / (count - 1)) * grid.x.step).roundToInt().coerceIn(0, width - 1)
            }.distinct()
            val threshold = (xs.size * .8).roundToInt()
            val edgeCount = max(4, xs.size / 7)
            val edgeBins = IntArray(4096)
            val representatives = IntArray(4096)
            val touched = IntArray(xs.size)
            var start = -1
            var last = -1
            var color: IntArray? = null
            var pending: IntArray? = null
            var pendingAt = -1
            var gap = 0
            fun finish(top: Int, bottom: Int) {
                if (top >= 0 && bottom - top >= minHeight) result += Card(day, left, right, top, bottom)
            }
            for (y in grid.top until grid.bottom) {
                var occupied = 0
                var bestBin = -1
                var touchedN = 0
                for ((i, x) in xs.withIndex()) {
                    val packed = pixel(x, y)
                    val r = packed shr 16 and 255
                    val g = packed shr 8 and 255
                    val b = packed and 255
                    val diff = max(abs(r - bg[0]), max(abs(g - bg[1]), abs(b - bg[2])))
                    if (diff < 32) continue
                    occupied++
                    if (i in edgeCount until xs.size - edgeCount) continue
                    // Use only stable edge fill as a secondary signal: cards
                    // of different colors can abut with NO background gutter.
                    if (max(r, max(g, b)) - min(r, min(g, b)) < 15) continue
                    val bin = (r shr 4 shl 8) or (g shr 4 shl 4) or (b shr 4)
                    if (++edgeBins[bin] == 1) {
                        touched[touchedN++] = bin; representatives[bin] = packed
                    }
                    if (bestBin < 0 || edgeBins[bin] > edgeBins[bestBin]) bestBin = bin
                }
                val edgeFill = if (bestBin >= 0 && edgeBins[bestBin] >= edgeCount)
                    rgb(representatives[bestBin]) else null
                for (i in 0 until touchedN) edgeBins[touched[i]] = 0
                if (occupied < threshold) {
                    if (++gap >= 2) {
                        finish(start, last + 1)
                        start = -1; color = null; pending = null
                    }
                    continue
                }
                gap = 0
                if (start < 0) { start = y; color = null; pending = null }
                if (edgeFill != null) {
                    val previousColor = color
                    if (previousColor == null) color = edgeFill
                    else if (distance(previousColor, edgeFill) > 33) {
                        val prior = pending
                        if (prior == null || distance(prior, edgeFill) > 20) {
                            pending = edgeFill; pendingAt = y
                        } else if (y - pendingAt + 1 >= stableRows) {
                            finish(start, pendingAt)
                            start = pendingAt; color = edgeFill; pending = null
                        }
                    } else pending = null
                } else pending = null
                last = y
            }
            finish(start, last + 1)
        }
        return result
    }

    private fun roundedClock(y: Int, fit: Fit): String? {
        val minutes = (((y - fit.baseline) / fit.step * 60.0) / 5.0).roundToInt() * 5
        if (minutes !in 0..1439) return null
        return "%02d:%02d".format(java.util.Locale.ROOT, minutes / 60, minutes % 60)
    }

    private fun clean(text: String) = text.trim().replace(Regex("\\s+"), " ")
        // The colored card edge occasionally becomes an OCR vertical bar just
        // before Chinese lettering. Do not alter bars within real course text.
        .replaceFirst(Regex("^[|｜]\\s*(?=\\p{IsHan})"), "").take(256)

    private fun isRoom(value: String): Boolean =
        Regex("^(?:[A-Za-z]{0,4}[- ]?\\d{2,6}[A-Za-z]?|(?:教室|地點).{0,20}|TBA|TBD|Room\\s+.+)$",
            RegexOption.IGNORE_CASE).matches(value)

    private fun likelyTeacher(value: String): Boolean =
        Regex("^[\\p{IsHan}·]{2,6}$").matches(value) &&
            noneCourseSuffixes(value) ||
        Regex("^[A-Za-z][A-Za-z. '-]{2,40}$").matches(value) && value.contains(' ')

    private fun noneCourseSuffixes(value: String): Boolean =
        listOf("練習", "實習", "課程", "概論", "英文", "聽力", "研究", "會計", "數學", "語文", "體育", "實驗").none { value.endsWith(it) }

    private fun joinName(parts: List<String>): String = parts.fold("") { acc, part ->
        if (acc.isEmpty()) part else if (acc.last().code in 0x2e80..0xffff && part.first().code in 0x2e80..0xffff) acc + part
        else "$acc $part"
    }.take(256)

    private fun candidate(card: TimetableCardRegion, lines: List<TimetableTextBox>, tokens: List<TimetableTextBox>): ScreenshotClassCandidate {
        fun within(box: TimetableTextBox) = box.x >= card.left && box.x < card.right &&
            box.y >= card.top && box.y < card.bottom
        val selected = mutableListOf<TimetableTextBox>()
        for (line in lines.filter { it.y in card.top.toDouble()..card.bottom.toDouble() }) {
            val fraction = (min(line.right, card.right).toDouble() - max(line.left, card.left)) /
                (line.right - line.left).coerceAtLeast(1)
            if (within(line) && fraction >= .75) selected += line
            else if (fraction > 0) {
                selected += tokens.filter { within(it) && abs(it.y - line.y) <= max(4.0, (line.bottom-line.top)*.6) }
            }
        }
        val rows = mutableListOf<MutableList<TimetableTextBox>>()
        for (box in selected.distinct().sortedWith(compareBy({ it.y }, { it.x }))) {
            val row = rows.lastOrNull()?.takeIf { abs(it.first().y-box.y) <= max(4.0,(box.bottom-box.top)*.45) }
            if (row == null) rows += mutableListOf(box) else row += box
        }
        val raw = rows.map { row -> joinName(row.sortedBy { it.left }.map { clean(it.text) }.filter { it.isNotBlank() }) }
            .filter { it.isNotBlank() }
        val content = raw.toMutableList()
        val room = if (content.firstOrNull()?.let(::isRoom) == true) content.removeAt(0) else ""
        val teacher = if (content.size >= 2 && likelyTeacher(content.last())) content.removeAt(content.lastIndex) else ""
        val name = joinName(content)
        val note = when {
            name.isBlank() -> "No course name recognized. Enter the course details."
            card.note != "Times are estimates. Check start and end times." -> card.note
            room.isBlank() || teacher.isBlank() -> "Check room, instructor and estimated times."
            else -> card.note
        }
        return ScreenshotClassCandidate(card.day,card.start,card.end,name,room,teacher,raw.joinToString(" · "),note)
    }
}
