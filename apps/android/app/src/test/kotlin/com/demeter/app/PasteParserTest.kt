package com.demeter.app

import com.demeter.app.data.PasteParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

class PasteParserTest {

    private val zone = ZoneId.of("America/Los_Angeles")
    private val now = ZonedDateTime.of(2026, 10, 27, 15, 0, 0, 0, zone).toInstant()

    @Test
    fun `pasted whole days name a day, the same way a screenshot does`() {
        val r = PasteParser.parse("Weekly limit 40% used, resets in 2 days", now, zone)
        assertEquals(LocalDate.of(2026, 10, 29).atStartOfDay(zone).toInstant(), r.resetAt)
        assertFalse(r.resetTimeShown)
        assertEquals(60, r.effectiveRemaining)
    }

    @Test
    fun `hours or minutes make it an exact moment`() {
        val r = PasteParser.parse("62% used · resets in 2 days 4 hours", now, zone)
        assertEquals(now.plus(Duration.ofHours(52)), r.resetAt)
        assertTrue(r.resetTimeShown)
        assertEquals(now.plus(Duration.ofMinutes(58)), PasteParser.parse("resets in 58 min", now, zone).resetAt)
    }

    @Test
    fun `no reset phrase gives no reset`() {
        val r = PasteParser.parse("38% remaining", now, zone)
        assertNull(r.resetAt)
        assertTrue(r.resetTimeShown)
    }
}
