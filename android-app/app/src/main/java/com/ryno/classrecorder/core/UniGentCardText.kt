package com.ryno.classrecorder.core

import java.text.Normalizer

/** Physical ink bands, in source crop coordinates. Empty text still occupies a real row. */
internal data class UniGentInkRow(val top: Int, val bottom: Int, val text: String, val clipped: Boolean = false, val uncertain: Boolean = false) {
    val height get() = (bottom - top).coerceAtLeast(1)
}

internal data class UniGentReading(val text:String,val confidence:Double,val coverage:Double,val uncertain:Boolean=false)

internal object UniGentCardText {
    private val han = Regex("\\p{IsHan}")
    private val roomNumber = Regex("^(?=.{1,35}$)[\\p{IsHan}A-Za-z0-9_ ()（）.-]*\\d{2,}[\\p{IsHan}A-Za-z0-9 ·…()（）.-]*$")
    private val roomName = Regex("(教室|實驗室|實習室|演講廳|教學館|體育館|操場|球場|游泳池|未定|待定|待排|classroom|^room\\b)", RegexOption.IGNORE_CASE)
    private val explicitTeacher = Regex("(老師|教師|教授|講師)$|^(prof\\.?|dr\\.?)\\s+", RegexOption.IGNORE_CASE)
    private val latinName = Regex("^[A-Z][a-z'-]+ [A-Z][a-z'-]+$")
    private val trailingDots = Regex("(…+|[.．。·]{2,})\\s*$")

    /** Readings from the same row may disagree even when the model is confident.
     * Favor repeated content, realistic occupied width, and known location syntax,
     * without using private course or teacher dictionaries. */
    fun choose(readings:List<UniGentReading>,room:Boolean):UniGentReading {
        val normalized=readings.map { it.copy(text=clean(it.text)) }.filter{it.text.isNotBlank()}
        if(normalized.isEmpty())return UniGentReading("",0.0,0.0,true)
        fun key(s:String)=s.replace(Regex("\\s+"),"").trimEnd('.', '…','．')
        val keys=normalized.map{key(it.text)}
        fun score(r:UniGentReading):Double {
            val text=key(r.text)
            val same=keys.count{it==text}
            val completeness=text.sumOf{if(han.matches(it.toString())) 1.0 else if(it.isLetterOrDigit()) .6 else .2}
            val domain=if(room && roomName.containsMatchIn(text)) .24 else 0.0
            return same*.28+r.confidence*.54+r.coverage*.65+minOf(completeness,14.0)*.07+domain
        }
        val selected=normalized.maxByOrNull{score(it)}!!
        return selected.copy(uncertain=keys.distinct().size>1)
    }

    /** Prefer source pixels/layout over guessing that every short Chinese phrase is a personal name. */
    fun read(card: TimetableCardRegion, rows: List<UniGentInkRow>): ScreenshotClassCandidate {
        val visible = rows.sortedBy { it.top }.map { it.copy(text = clean(it.text)) }
        val notes = mutableSetOf<String>()
        if (card.note.isNotBlank()) notes += card.note
        if (visible.any { it.text.isBlank() }) notes += "Some visible text could not be read."
        if (visible.any { it.uncertain }) notes += "Some text wasn't clear. Check it against your screenshot."
        val first = visible.firstOrNull()
        val roomByText = first != null && (roomNumber.matches(first.text) || roomName.containsMatchIn(first.text))
        // UniGent's room uses a smaller face and precedes the larger course title.
        val roomByLayout = first != null && visible.size >= 2 && first.height < visible[1].height * .94
        val roomRow = first?.takeIf { roomByText || roomByLayout }
        val body = if (roomRow != null) visible.drop(1) else visible
        val last = body.lastOrNull()
        val prev = body.getOrNull(body.lastIndex - 1)
        // Latin/numeric room glyphs are often shorter than their nominal font;
        // measure the actual preceding title rather than extrapolating from the room alone.
        val titleFont=body.dropLast(1).maxOfOrNull { it.height }?.toDouble() ?: 0.0
        val bodyFont = maxOf(roomRow?.let { it.height * 1.22 } ?: 0.0,
            if (roomRow != null) minOf(titleFont,roomRow.height*1.8) else titleFont)
        val titleSuffix=last?.text?.trim().orEmpty().let{
            Regex("^(?:[ⅠⅡⅢⅣⅤⅥⅦⅧⅨⅩIVX0-9]+|[（(][一二三四五六七八九十IVX0-9-]+[）)]?)$").matches(it)
        }
        val isFooter = last != null && prev != null && !titleSuffix && (
            explicitTeacher.containsMatchIn(last.text) ||
                // Footer line can use a smaller font and tighter gap on compact layouts.
                // Require BOTH signals for the tighter rule, retaining the larger-gap
                // rule for a pinned teacher after a partially masked title.
                ((last.top - prev.bottom) >= bodyFont * .32 && last.height <= bodyFont * 1.06) ||
                (titleFont > 0 && last.height <= titleFont * .86 &&
                    last.top-prev.bottom >= titleFont * .23 && roomRow != null) ||
                (latinName.matches(last.text) && !han.containsMatchIn(prev.text) && roomRow != null &&
                    last.top - prev.bottom >= prev.height * .22)
            )
        val titleRows = if (isFooter) body.dropLast(1) else body
        // A short card can hide the lower portion of the second title line behind its
        // pinned instructor. Never turn a handful of stroke tips into a guessed title.
        val normalizedHeight = maxOf(bodyFont, titleRows.maxOfOrNull { it.height }?.toDouble() ?: 0.0)
        val broken = titleRows.drop(1).filter { it.height < normalizedHeight * .50 &&
            !trailingDots.containsMatchIn(it.text) }
        val title = titleRows.filterNot { it in broken }.map { it.text }.filter { it.isNotEmpty() }.fold("") { a, b -> join(a, b) }
        if (title.isBlank()) notes += "Course title unreadable; enter it before importing."
        if (roomRow != null && (roomRow.clipped || trailingDots.containsMatchIn(roomRow.text))) {
            notes += "Room is cut off in the image."
        }
        if (broken.isNotEmpty() || titleRows.any { it.clipped || trailingDots.containsMatchIn(it.text) }) {
            notes += "Course title is cut off in the image."
        }
        if (isFooter && (last!!.clipped || trailingDots.containsMatchIn(last.text))) {
            notes += "Teacher is cut off in the image."
        }
        if (roomRow == null && visible.isNotEmpty()) notes += "Couldn't find the room. Check the details."
        val originalRoom=roomRow?.text.orEmpty()
        val roomCode=originalRoom.replace(Regex("(?<=\\d)\\s+(?=\\d)"),"")
            .replace(Regex("^([A-Z])[Oo](?=\\d{2,}(?:[\\p{IsHan}(]|$))")){it.groupValues[1]+"0"}
        if(roomCode!=originalRoom && originalRoom.any{it=='O'||it=='o'})
            notes += "Check 0 vs. O in the room code."
        return ScreenshotClassCandidate(card.day,card.start,card.end,title,
            roomCode,if (isFooter) last!!.text else "",
            visible.map { it.text }.filter { it.isNotEmpty() }.joinToString(" · "),
            notes.joinToString(" "))
    }

    fun clean(s: String): String = Normalizer.normalize(s,Normalizer.Form.NFKC).trim().replace(Regex("[.．]{3,}$"),"…")
        .replace(Regex("[(]{2,}(?=\\d+\\))"),"(").replace(Regex("(?<=\\p{IsHan})\\s+(?=\\p{IsHan})"), "")
        .replace(Regex("^[|｜]\\s*(?=\\p{IsHan})"), "").replace(Regex("\\s+"), " ")

    fun join(a: String, b: String): String {
        if (a.isEmpty() || b.isEmpty()) return a + b
        val ascii = a.last().code < 128 && a.last().isLetterOrDigit() &&
            b.first().code < 128 && b.first().isLetterOrDigit()
        return a + (if (ascii) " " else "") + b
    }
}
