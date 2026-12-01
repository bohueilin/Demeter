package com.demeter.app

import com.demeter.app.platform.TimeFormat
import com.demeter.app.ui.screens.primaryMetric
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
    fun `a day-only reset counts in days, never down to midnight`() {
        val zone = java.time.ZoneId.of("America/Los_Angeles")
        val oct31 = java.time.LocalDate.of(2026, 10, 31).atStartOfDay(zone).toInstant()
        val at = { iso: String -> java.time.ZonedDateTime.parse(iso).toInstant() }
        assertEquals("in 2 days", TimeFormat.untilReset(oct31, timeShown = false, now = at("2026-10-29T15:00-07:00[America/Los_Angeles]"), zone = zone))
        assertEquals("tomorrow", TimeFormat.untilReset(oct31, timeShown = false, now = at("2026-10-30T23:30-07:00[America/Los_Angeles]"), zone = zone))
        // Past midnight but still the reset day: the reset may be hours away, not "passed".
        assertEquals("today", TimeFormat.untilReset(oct31, timeShown = false, now = at("2026-10-31T09:00-07:00[America/Los_Angeles]"), zone = zone))
        assertEquals("already passed", TimeFormat.untilReset(oct31, timeShown = false, now = at("2026-11-01T08:00-08:00[America/Los_Angeles]"), zone = zone))
        // A shown time keeps the exact countdown.
        assertEquals(TimeFormat.untilPhrase(oct31, at("2026-10-30T23:30-07:00[America/Los_Angeles]")),
            TimeFormat.untilReset(oct31, timeShown = true, now = at("2026-10-30T23:30-07:00[America/Los_Angeles]"), zone = zone))
    }

    @Test
    fun `a ring for a day-only reset names the day, never a countdown to midnight`() {
        val zone = java.time.ZoneId.of("America/Los_Angeles")
        val at = { iso: String -> java.time.ZonedDateTime.parse(iso).toInstant() }
        val oct31 = java.time.LocalDate.of(2026, 10, 31).atStartOfDay(zone).toInstant()
        val window = com.demeter.domain.model.UsageWindow(
            id = "w", accountId = "a", label = "Weekly limit",
            kind = com.demeter.domain.model.WindowKind.WEEKLY,
            capacity = com.demeter.domain.model.CapacityState.UnknownLimit("not observed this cycle"),
            resetAt = oct31, windowDuration = null, observedAt = at("2026-10-24T09:00-07:00[America/Los_Angeles]"),
            source = com.demeter.domain.model.SourceType.SCREENSHOT,
            confirmation = com.demeter.domain.model.ConfirmationState.UNREVIEWED,
            resetTimeShown = false,
        )
        val evening = at("2026-10-30T19:00-07:00[America/Los_Angeles]")
        assertEquals("Tomorrow" to "resets", primaryMetric(window, evening, zone))
        assertEquals("In 2 days" to "resets", primaryMetric(window, at("2026-10-29T12:00-07:00[America/Los_Angeles]"), zone))
        assertEquals("Today" to "resets", primaryMetric(window, at("2026-10-31T09:00-07:00[America/Los_Angeles]"), zone))
        assertEquals("Reset" to "passed", primaryMetric(window, at("2026-11-01T08:00-08:00[America/Los_Angeles]"), zone))
        // A reset with a shown time keeps its exact countdown.
        assertEquals("5h" to "until reset", primaryMetric(window.copy(resetTimeShown = true), evening, zone))
    }

    @Test
    fun `a reset the screen gave only a day for never shows a clock time`() {
        val utc = java.time.ZoneOffset.UTC
        val inTwoDays = java.time.Instant.parse("2026-12-02T17:43:00Z")
        assertEquals("Dec 2, 2026 · time not shown", TimeFormat.parsedResetLabel(inTwoDays, timeShown = false, zone = utc))
        assertEquals("Dec 2, 2026 5:43 PM", TimeFormat.parsedResetLabel(inTwoDays, timeShown = true, zone = utc))
    }
}
