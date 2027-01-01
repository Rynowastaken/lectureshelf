package com.ryno.classrecorder.ui.screens

import org.junit.Assert.*
import org.junit.Test

class UniGentReviewSelectionTest {
    private fun row(id: Int, day: Int, start: String, end: String, name: String) =
        ScreenshotReviewRow(id, ManualClassChange(day=day,start=start,end=end,name=name))

    @Test fun selectValidChecksOnlyNewCandidates() {
        val rows = listOf(
            row(0,0,"08:00","09:00","Duplicate"),
            row(1,0,"09:00","10:00","Adjacent"),
            row(2,0,"09:30","10:30","Conflicts with selected"),
            row(3,1,"09:30","10:30","Different weekday"),
            row(4,2,"11:00","11:50","")
        )
        val values = selectValidScreenshotRows(rows)
        assertEquals(listOf(true,true,false,true,false),values.map{it.selected})
        assertNull(screenshotReviewError(values[0],values.filter{it.selected}))
        assertNull(screenshotReviewError(values[1],values.filter{it.selected}))
        assertNotNull(screenshotReviewError(values[2],values.filter{it.selected}))
    }
}
