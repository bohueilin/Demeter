package com.demeter.app

import com.demeter.app.platform.TimeFormat
import org.junit.Assert.assertEquals
import org.junit.Test

class TimeFormatTest {

    @Test
    fun `lead zero reads as at reset`() {
        assertEquals("at reset", TimeFormat.leadDescription(0))
        assertEquals("1d before reset", TimeFormat.leadDescription(24 * 60))
        assertEquals("4h before reset", TimeFormat.leadDescription(240))
    }

    @Test
    fun `warnings come first, largest first, then the reset notice`() {
        assertEquals(
            "3d, 2d, 1d before reset · at reset",
            TimeFormat.leadsDescription(listOf(0, 24 * 60, 3 * 24 * 60, 2 * 24 * 60)),
        )
        assertEquals("at reset", TimeFormat.leadsDescription(listOf(0)))
        assertEquals("1h before reset", TimeFormat.leadsDescription(listOf(60)))
        assertEquals("", TimeFormat.leadsDescription(emptyList()))
    }

    @Test
    fun `a reset the screen gave only a day for never shows a clock time`() {
        val utc = java.time.ZoneOffset.UTC
        val inTwoDays = java.time.Instant.parse("2026-12-02T17:43:00Z")
        assertEquals("Dec 2, 2026 · time not shown", TimeFormat.parsedResetLabel(inTwoDays, timeShown = false, zone = utc))
        assertEquals("Dec 2, 2026 5:43 PM", TimeFormat.parsedResetLabel(inTwoDays, timeShown = true, zone = utc))
    }
}
