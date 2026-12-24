package com.demeter.app

import com.demeter.app.platform.TimeFormat
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

class TimeFormatTest {

    private val la = ZoneId.of("America/Los_Angeles")
    private fun at(iso: String): Instant = LocalDateTime.parse(iso).atZone(la).toInstant()
    private fun until(reset: String, now: String, timeShown: Boolean = true) =
        TimeFormat.untilReset(at(reset), timeShown, at(now), la)

    @Test
    fun `reminder times are written out, the reset itself last`() {
        assertEquals("3 days, 1 day before · when it resets", TimeFormat.leadsDescription(listOf(0, 24 * 60, 3 * 24 * 60)))
        assertEquals("when it resets", TimeFormat.leadsDescription(listOf(0)))
        assertEquals("1 hour before", TimeFormat.leadsDescription(listOf(60)))
        assertEquals("", TimeFormat.leadsDescription(emptyList()))
        assertEquals("90 minutes", TimeFormat.leadPhrase(90))
    }

    @Test
    fun `under a day away a reset is a countdown, further off it is a day`() {
        assertEquals("in 45 min", until("2026-11-03T12:45", now = "2026-11-03T12:00"))
        assertEquals("in 9h 20m", until("2026-11-03T21:20", now = "2026-11-03T12:00"))
        assertEquals("tomorrow, 1:31 PM", until("2026-11-04T13:31", now = "2026-11-03T12:00"))
        assertEquals("Nov 10, in 7 days", until("2026-11-10T13:31", now = "2026-11-03T12:00"))
        assertEquals("already passed", until("2026-11-03T11:00", now = "2026-11-03T12:00"))
    }

    @Test
    fun `days are counted on the calendar, so the count agrees with the weekday beside it`() {
        // 5 days and 3 hours away, but six midnights: Sunday evening to Saturday is "in 6 days".
        assertEquals("Sat, in 6 days", until("2026-11-07T01:00", now = "2026-11-01T22:00"))
        // Across the change from daylight saving time.
        assertEquals("Mon, in 2 days", until("2026-11-02T09:00", now = "2026-10-31T21:00"))
    }

    @Test
    fun `a day-only reset counts in days, never down to midnight`() {
        fun day(now: String) = until("2026-10-31T00:00", now, timeShown = false)
        assertEquals("Sat, in 2 days", day("2026-10-29T15:00"))
        assertEquals("tomorrow", day("2026-10-30T23:30"))
        // Past midnight but still the reset day: the reset may be hours away, not "passed".
        assertEquals("today", day("2026-10-31T09:00"))
        assertEquals("already passed", day("2026-11-01T08:00"))
    }

    @Test
    fun `an age is given in the largest unit that is still true`() {
        fun ago(past: String) = TimeFormat.agoPhrase(at(past), at("2026-11-03T12:00"), la)
        assertEquals("just now", ago("2026-11-03T11:59:30"))
        assertEquals("25 min ago", ago("2026-11-03T11:35"))
        assertEquals("3h 5m ago", ago("2026-11-03T08:55"))
        assertEquals("yesterday", ago("2026-11-02T09:00"))
        assertEquals("2 days ago", ago("2026-11-01T22:00"))
    }

    @Test
    fun `a reset the screen gave only a day for never shows a clock time`() {
        val utc = java.time.ZoneOffset.UTC
        val inTwoDays = Instant.parse("2026-12-02T17:43:00Z")
        assertEquals("Dec 2, 2026 · time not shown", TimeFormat.parsedResetLabel(inTwoDays, timeShown = false, zone = utc))
        assertEquals("Dec 2, 2026 5:43 PM", TimeFormat.parsedResetLabel(inTwoDays, timeShown = true, zone = utc))
    }
}
