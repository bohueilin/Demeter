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
}
