package com.ryno.classrecorder.core

import org.junit.Assert.*
import org.junit.Test

class UniGentCardTextTest {
    private val card=TimetableCardRegion(2,"10:10","12:00",4,5,160,215,"Verify estimated times.")
    private fun row(t:Int,b:Int,v:String,clipped:Boolean=false)=UniGentInkRow(t,b,v,clipped)

    @Test fun physicalFontAndGapSeparateTwoTitleLinesFromInstructor() {
        val a=UniGentCardText.read(card,listOf(row(9,28,"綠館318"),row(33,55,"近代文化"),
            row(60,82,"研 討"),row(94,112,"白小青、林小紫")))
        assertEquals("綠館318",a.room)
        assertEquals("近代文化研討",a.name)
        assertEquals("白小青、林小紫",a.teacher)
    }
    @Test fun smallLastWrappedGlyphIsNotAnInstructor() {
        val a=UniGentCardText.read(card,listOf(row(10,29,"A401"),row(34,56,"活字排版"),
            row(62,80,"II")))
        assertEquals("活字排版II",a.name)
        assertEquals("",a.teacher)
    }
    @Test fun roomEllipsisAndCroppedTitleAreNeverExpanded() {
        val a=UniGentCardText.read(card,listOf(row(10,28,"R402教室(實…"),
            row(34,56,"創作"),row(61,68,"工",true)))
        assertEquals("R402教室(實…",a.room)
        assertEquals("創作",a.name)
        assertEquals("",a.teacher)
        assertTrue(a.note.contains("Room is cut off"))
        assertTrue(a.note.contains("Course title is cut off"))
    }
    @Test fun pinnedFooterAfterInternallyClippedTitleIsStillInstructor() {
        val a=UniGentCardText.read(card,listOf(row(11,29,"X306"),row(34,61,"Pixel繪圖"),
            row(62,70,"□"),row(78,96,"白小青")))
        assertEquals("Pixel繪圖",a.name)
        assertEquals("白小青",a.teacher)
        assertTrue(a.note.contains("Course title is cut off"))
    }
    @Test fun unreadableTitleDoesNotConsumeTeacherOrInventAName() {
        val a=UniGentCardText.read(card,listOf(row(9,28,"A102"),row(33,55,""),
            row(67,85,"白老師")))
        assertEquals("A102",a.room)
        assertEquals("",a.name)
        assertEquals("白老師",a.teacher)
        assertTrue(a.note.contains("unreadable"))
    }
    @Test fun missingAllInkRetainsEditableCardAndTimes() {
        val a=UniGentCardText.read(card,emptyList())
        assertEquals("",a.name)
        assertEquals("10:10",a.start)
        assertTrue(a.note.contains("unreadable"))
    }
    @Test fun ordinaryAsciiTitleKeepsSpacesAndDoesNotPickShortCourseAsInstructor() {
        val a=UniGentCardText.read(card,listOf(row(5,24,"T404"),row(29,51,"Urban"),
            row(56,78,"Design"),row(90,109,"Lee Palmer")))
        assertEquals("Urban Design",a.name)
        assertEquals("Lee Palmer",a.teacher)
    }
    @Test fun consensusPreservesRealWordsAndFlagsAlternateReadings() {
        val choice=UniGentCardText.choose(listOf(
            UniGentReading("電腦繪圖",.89,.95),
            UniGentReading("電腦繪圖",.81,.97),
            UniGentReading("電腦緯圖",.91,.96)
        ),false)
        assertEquals("電腦繪圖",choice.text)
        assertTrue(choice.uncertain)
    }
    @Test fun structuredRoomCodeAndCompatibilityPunctuation() {
        val a=UniGentCardText.read(card,listOf(row(10,28,"RO42教室(實..."),
            row(34,56,"繪圖專題(⑴")))
        assertEquals("R042教室(實…",a.room)
        assertEquals("繪圖專題(1)",a.name)
        assertTrue(a.note.contains("0 vs. O"))
    }
    @Test fun compactNumericRoomUsesTitleFontToIdentifySmallerTeacher() {
        val a=UniGentCardText.read(card,listOf(row(9,23,"E306"),
            row(35,59,"素描基礎"),row(66,85,"吳小紅")))
        assertEquals("E306",a.room)
        assertEquals("素描基礎",a.name)
        assertEquals("吳小紅",a.teacher)
    }
    @Test fun compactWrappedTitleSuffixIsNeverInstructor() {
        val a=UniGentCardText.read(card,listOf(row(9,23,"E307"),
            row(35,59,"數位媒體"),row(65,85,"(二)")))
        assertEquals("數位媒體(二)",a.name)
        assertEquals("",a.teacher)
    }
    @Test fun aPhysicalRoomLineNeedNotContainANumber() {
        val a=UniGentCardText.read(card,listOf(row(10,28,"松林場"),row(34,56,"實地考察")))
        assertEquals("松林場",a.room)
        assertEquals("實地考察",a.name)
        assertEquals("",a.teacher)
    }
}
