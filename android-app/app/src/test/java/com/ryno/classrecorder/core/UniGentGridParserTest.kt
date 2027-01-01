package com.ryno.classrecorder.core

import org.junit.Assert.*
import org.junit.Test

/** Synthetic geometry inspired by the visible weekly grid, not a real timetable. */
class UniGentGridParserTest {
    private class Fixture {
        val width = 921
        val height = 2048
        val image = IntArray(width * height) { 0xff17171a.toInt() }
        val lines = mutableListOf<TimetableTextBox>()
        val tokens = mutableListOf<TimetableTextBox>()

        init {
            lines += TimetableTextBox("第4週 · 單週", 20, 230, 230, 270)
            // Mon–Fri header: separate OCR elements even if one recognized line.
            lines += TimetableTextBox("一 二 三 四 五", 140, 405, 845, 438)
            for (day in 0..4) {
                val x = 156 + 168 * day
                tokens += TimetableTextBox(listOf("一","二","三","四","五")[day],x-10,409,x+10,433)
                // Dates beneath the headings must not become hour anchors.
                lines += TimetableTextBox((20+day).toString(),x-12,451,x+12,475)
            }
            for (hour in 8..18) {
                val y = 515 + (hour-8)*127
                lines += TimetableTextBox(hour.toString(),26,y-10,55,y+10)
            }
        }

        fun card(day: Int, top: Int, bottom: Int, color: Int, text: List<String>) {
            val left = 76 + day * 168
            val right = left + 161
            for (y in top until bottom) for (x in left until right) image[y*width+x]=color
            for ((i,t) in text.withIndex()) {
                val y = top+5+i*15
                if (y+12<bottom) lines += TimetableTextBox(t,left+6,y,right-7,y+12)
            }
        }
        fun scan() = UniGentGridParser.parse(width,height,lines,tokens){x,y->image[y*width+x]}
    }

    @Test fun extractsWeekdayAndFiveMinuteEstimatedTimesFromColoredCardBounds() {
        val f=Fixture()
        f.card(0,538,769,0xff634ca3.toInt(),listOf("3701","商務資料分析","練習","陳老師"))
        f.card(1,792,896,0xff32585a.toInt(),listOf("A101","Business English","Jane Doe"))
        f.card(2,1205,1552,0xff925275.toInt(),listOf("教室未定","數位創作","王老師"))
        val result=f.scan()
        assertTrue(result.weekSpecific)
        assertNull(result.issue)
        assertEquals(3,result.classes.size)
        val a=result.classes[0]
        assertEquals(0,a.day);assertEquals("08:10",a.start);assertEquals("10:00",a.end)
        assertEquals("商務資料分析練習",a.name);assertEquals("3701",a.room);assertEquals("陳老師",a.teacher)
        val b=result.classes[1]
        assertEquals(1,b.day);assertEquals("10:10",b.start);assertEquals("11:00",b.end)
        assertEquals("Business English",b.name);assertEquals("Jane Doe",b.teacher)
        val c=result.classes[2]
        assertEquals("13:25",c.start);assertEquals("16:10",c.end)
        assertEquals("教室未定",c.room)
    }

    @Test fun preservesAdjacentCardsAndDoesNotMergeSameColorAcrossGutter() {
        val f=Fixture()
        f.card(3,1023,1087,0xff60458a.toInt(),listOf("302","Design"))
        f.card(3,1087,1150,0xff386d63.toInt(),listOf("303","Data"))
        f.card(4,600,650,0xff85465c.toInt(),listOf("304","Math"))
        f.card(4,654,720,0xff85465c.toInt(),listOf("305","Writing"))
        val result=f.scan()
        assertNull(result.issue);assertEquals(4,result.classes.size)
        assertEquals(listOf("Design","Data","Math","Writing"),result.classes.map{it.name})
    }

    @Test fun actualSyntheticRasterPreservesTextOccludedLongAndShortCards() {
        val f=Fixture()
        f.card(0,538,769,0xff634ca3.toInt(),listOf("3701","商務資料分析","練習","陳老師"))
        f.card(1,792,896,0xff32585a.toInt(),listOf("A101","Accounting","Jane Doe"))
        f.card(2,1205,1552,0xff925275.toInt(),listOf("教室未定","數位創作","王老師"))
        f.card(3,1023,1087,0xff60458a.toInt(),listOf("302","Design"))
        f.card(3,1087,1150,0xff386d63.toInt(),listOf("303","Data"))
        f.card(4,600,650,0xff85465c.toInt(),listOf("304","Math"))
        f.card(4,654,720,0xff85465c.toInt(),listOf("305","Writing"))
        // Exact synthetic screenshot used by emulator OCR QA, with real white
        // text antialiasing and rounded card edges. No user's image or timetable.
        // Android JVM test compilation excludes java.desktop, so this companion
        // gzip is the lossless RGB raster extracted from the synthetic PNG.
        val bytes = java.util.zip.GZIPInputStream(requireNotNull(
            javaClass.getResourceAsStream("/unigent-synthetic-grid.rgb.gz"))).use { it.readBytes() }
        assertEquals(921*2048*3,bytes.size)
        fun pixel(x: Int,y: Int): Int {
            val i=(y*921+x)*3
            return ((bytes[i].toInt() and 255) shl 16) or ((bytes[i+1].toInt() and 255) shl 8) or
                (bytes[i+2].toInt() and 255)
        }
        // Include small OCR-center variations; sparse point sampling was brittle.
        for (offset in listOf(-4, 0, 4)) {
            val tokens = f.tokens.map { it.copy(left=it.left+offset,right=it.right+offset) }
            val result=UniGentGridParser.parse(921,2048,f.lines,tokens, pixel=::pixel)
            assertNull(result.issue)
            assertEquals("all seven cards with x offset $offset",7,result.classes.size)
            val monday=result.classes.first()
            assertEquals("08:10",monday.start);assertEquals("10:00",monday.end)
            assertEquals("商務資料分析練習",monday.name)
            val friday=result.classes.filter { it.day == 4 }
            assertEquals(listOf("Math","Writing"),friday.map { it.name })
            assertEquals("08:40",friday[0].start);assertEquals("09:05",friday[0].end)
            assertEquals("09:05",friday[1].start)
        }
    }

    @Test fun actualMlKitBoxesRecoverMorningCardsWhenHourEightAndMondayAreMissing() {
        // Reproduce the precise on-device bundled Chinese recognizer output.
        // It missed both the first hour and the Monday heading, but recognized
        // the early cards' text. All data below belongs to the synthetic PNG.
        val recorded = requireNotNull(javaClass.getResourceAsStream("/unigent-synthetic-ocr.tsv"))
            .bufferedReader().useLines { lines -> lines.filter { !it.startsWith("#") && it.isNotBlank() }
                .map { row -> val fields=row.split('\t');
                    fields[0] to TimetableTextBox(fields[1],fields[2].toInt(),fields[3].toInt(),fields[4].toInt(),fields[5].toInt())
                }.toList() }
        val lines=recorded.filter { it.first=="L" }.map { it.second }
        val anchors=recorded.filter { it.first=="A" }.map { it.second }
        assertFalse(lines.any { it.text=="8" && it.y<700 })
        assertFalse(lines.any { it.text=="一" && it.y<500 })
        val raster=java.util.zip.GZIPInputStream(requireNotNull(
            javaClass.getResourceAsStream("/unigent-synthetic-grid.rgb.gz"))).use { it.readBytes() }
        fun pixel(x: Int,y: Int): Int {
            val i=(y*921+x)*3
            return ((raster[i].toInt() and 255) shl 16) or ((raster[i+1].toInt() and 255) shl 8) or
                (raster[i+2].toInt() and 255)
        }
        val result=UniGentGridParser.parse(921,2048,lines,emptyList(),anchors,pixel=::pixel)
        assertNull(result.issue)
        assertTrue(result.weekSpecific)
        assertEquals(7,result.classes.size)
        val mon=result.classes.first()
        assertEquals("08:10",mon.start);assertEquals("10:00",mon.end)
        assertEquals("商務資料分析練習",mon.name);assertEquals("3701",mon.room);assertEquals("陳老師",mon.teacher)
        assertTrue(mon.note.contains("Start time estimated"))
        val fri=result.classes.filter { it.day==4 }
        assertEquals(listOf("Math","Writing"),fri.map { it.name })
        assertEquals("08:40",fri[0].start);assertEquals("09:05",fri[0].end)
        assertEquals("304",fri[0].room)
        assertEquals("09:05",fri[1].start);assertEquals("09:35",fri[1].end)
    }

    @Test fun extrapolatesAtMostTwoHoursAndNeverScansWeekdayHeader() {
        val f=Fixture()
        f.card(0,538,769,0xff634ca3.toInt(),listOf("3701","|課程練習","陳老師"))
        f.card(1, 400, 470,0xff634ca3.toInt(),emptyList())
        f.lines.removeAll { it.x<70 && it.text in setOf("8","9") }
        var result=f.scan()
        assertEquals(1,result.classes.size)
        assertEquals("08:10",result.classes.single().start)
        assertEquals("課程練習",result.classes.single().name)
        // With three missing labels we do not extrapolate indefinitely.
        f.lines.removeAll { it.x<70 && it.text=="10" }
        result=f.scan()
        assertEquals("09:00",result.classes.single().start)
    }

    @Test fun bridgesTextStrokesButNotTrueDarkGutters() {
        val f=Fixture()
        f.card(0,538,769,0xff634ca3.toInt(),listOf("3701","Sample long class","Tutor"))
        // A five-pixel completely white text band is ambiguous, not a dark gap.
        for(y in 575..579)for(x in 76 until 237)f.image[y*f.width+x]=0xfff7f7f7.toInt()
        f.card(4,600,650,0xff85465c.toInt(),listOf("304","Math"))
        f.card(4,654,720,0xff85465c.toInt(),listOf("305","Writing"))
        val rows=f.scan().classes
        assertEquals(3,rows.size)
        assertEquals("08:10",rows.first().start)
        assertEquals("10:00",rows.first().end)
        assertEquals(listOf("Math","Writing"),rows.filter { it.day==4 }.map{it.name})
    }

    @Test fun alignsHourBoundariesToRepeatedRasterLinesInsteadOfOffsetLabelCenters() {
        val f = Fixture()
        // In this design labels are inset below their actual (subtle) gridline.
        // A naïve center-of-label fit shifts every class about ten minutes.
        for (i in f.lines.indices) {
            val box = f.lines[i]
            if (box.x < 70 && box.y > 500) f.lines[i] = box.copy(top=box.top+23,bottom=box.bottom+23)
        }
        for (hour in 8..18) {
            val line = 515 + (hour - 8) * 127
            for (y in line..line+1) for (x in 0 until f.width) f.image[y*f.width+x]=0xff28282a.toInt()
        }
        f.card(0,538,769,0xffc99da6.toInt(),emptyList())
        f.card(3,1205,1552,0xff94a3d3.toInt(),emptyList())
        // Missing the first hour must not shift the line-to-hour mapping.
        f.lines.removeAll { it.x < 70 && it.text == "8" }
        val g = UniGentGridParser.detectGeometry(f.width,f.height,f.lines,f.tokens){x,y->f.image[y*f.width+x]}
        assertNull(g.issue)
        assertEquals(listOf("08:10" to "10:00","13:25" to "16:10"), g.cards.map{it.start to it.end})
        assertEquals(538, g.cards[0].top); assertEquals(769, g.cards[0].bottom)
        assertTrue(g.cards[0].note.contains("Start time estimated"))
    }

    @Test fun countsBrightTextAsCardOccupancyButRejectsFloatingAddControl() {
        val f = Fixture()
        f.card(1,665,1023,0xffe6ded9.toInt(),emptyList())
        // Dense white glyphs on a very light fill leave little color evidence.
        for (y in 674..985) for (x in 252..395) {
            if ((x + 2 * y) % 11 < 7 && y % 22 < 15) f.image[y*f.width+x]=0xfffefefe.toInt()
        }
        // Right-aligned floating action button; it is tall and colorful but
        // narrower than a card and must not become Friday's nameless class.
        for (y in 1680..1790) for (x in 786..896) {
            if ((x-841)*(x-841) + (y-1735)*(y-1735) < 55*55) {
                f.image[y*f.width+x] = if (kotlin.math.abs(x-841)<3 || kotlin.math.abs(y-1735)<3)
                    0xffffffff.toInt() else 0xffcd80b4.toInt()
            }
        }
        for (offset in listOf(-4,0,4)) {
            val headers=f.tokens.map{it.copy(left=it.left+offset,right=it.right+offset)}
            val g=UniGentGridParser.detectGeometry(f.width,f.height,f.lines,headers){x,y->f.image[y*f.width+x]}
            assertNull(g.issue)
            val only = g.cards.single()
            assertEquals(1, only.day)
            assertEquals("09:10", only.start); assertEquals("12:00", only.end)
        }
    }

    @Test fun failsClosedWithoutEnoughGridAnchors() {
        val f=Fixture()
        f.card(1,792,896,0xff925275.toInt(),listOf("A101","Sample"))
        f.lines.removeAll { it.x<70 && it.y>500 }
        val result=f.scan()
        assertTrue(result.classes.isEmpty())
        assertNotNull(result.issue)
    }

    @Test fun cardsWithNoRecognizedTextRemainUncertainNotInvented() {
        val f=Fixture()
        f.card(2,1205,1552,0xff925275.toInt(),emptyList())
        val row=f.scan().classes.single()
        assertEquals("",row.name)
        assertEquals("",row.teacher)
        assertTrue(row.note.contains("No course name"))
    }
}
