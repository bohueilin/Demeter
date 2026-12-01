package com.demeter.domain

import com.demeter.domain.model.CadenceBasis
import com.demeter.domain.model.CadenceKind
import com.demeter.domain.model.CadencePolicy
import com.demeter.domain.model.CapacityState
import com.demeter.domain.model.ConfirmationState
import com.demeter.domain.model.Provider
import com.demeter.domain.model.ResetCadence
import com.demeter.domain.model.SourceType
import com.demeter.domain.model.UsageWindow
import com.demeter.domain.model.WindowKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

class CadencePolicyTest {

    private val week: Duration = Duration.ofDays(7)
    private val anchor: Instant = Instant.parse("2026-11-24T16:00:00Z") // Tue 11:00 AM EST

    private val documentedWeekly = ResetCadence(CadenceKind.FIXED_ANCHOR, week, CadenceBasis.VENDOR_DOCUMENTED)
    private val learnedWeekly = ResetCadence(CadenceKind.FIXED_ANCHOR, week, CadenceBasis.LEARNED)

    private fun window(
        kind: WindowKind = WindowKind.WEEKLY,
        label: String = kind.displayLabel,
        duration: Duration? = null,
    ) = UsageWindow(
        id = "win1", accountId = "acct1", label = label, kind = kind,
        capacity = CapacityState.Known(50), resetAt = anchor, windowDuration = duration,
        observedAt = anchor.minus(Duration.ofDays(1)),
        source = SourceType.MANUAL, confirmation = ConfirmationState.USER_EDITED,
    )

    private fun cadence(provider: Provider, w: UsageWindow = window(), history: List<Instant> = emptyList()) =
        CadencePolicy.cadenceFor(provider, w, history)

    /** Reset instants at the given offsets from [anchor], oldest first. */
    private fun resets(vararg offsets: Duration): List<Instant> = offsets.map { anchor.plus(it) }

    private fun days(n: Long) = Duration.ofDays(n)
    private fun hours(n: Long) = Duration.ofHours(n)
    private fun minutes(n: Long) = Duration.ofMinutes(n)

    // ---- registry ----

    @Test
    fun `claude weekly rows are a documented fixed weekly anchor from the first reading`() {
        val all = cadence(Provider.ANTHROPIC)
        assertEquals(documentedWeekly, all)
        assertTrue(all.projectable)
        // Model-scoped weekly rows follow the same per-account anchor.
        assertEquals(documentedWeekly, cadence(Provider.ANTHROPIC, window(label = "Weekly · Fable"), listOf(anchor)))
    }

    @Test
    fun `claude session starts on the first message and is never projected`() {
        val session = cadence(Provider.ANTHROPIC, window(WindowKind.SESSION))
        assertEquals(ResetCadence(CadenceKind.STARTS_ON_USE, hours(5), CadenceBasis.VENDOR_DOCUMENTED), session)
        assertFalse(session.projectable)
    }

    @Test
    fun `claude monthly credits and custom windows have no documented cadence`() {
        for (kind in listOf(WindowKind.MONTHLY, WindowKind.CREDITS, WindowKind.CUSTOM)) {
            assertEquals(kind.name, ResetCadence.UNKNOWN, cadence(Provider.ANTHROPIC, window(kind)))
        }
    }

    @Test
    fun `chatgpt windows start on use with their own duration`() {
        assertEquals(
            ResetCadence(CadenceKind.STARTS_ON_USE, minutes(300), CadenceBasis.VENDOR_DOCUMENTED),
            cadence(Provider.OPENAI, window(WindowKind.SESSION, duration = minutes(300))),
        )
        assertEquals(
            ResetCadence(CadenceKind.STARTS_ON_USE, week, CadenceBasis.VENDOR_DOCUMENTED),
            cadence(Provider.OPENAI, window(WindowKind.WEEKLY)),
        )
        assertEquals(
            ResetCadence(CadenceKind.STARTS_ON_USE, days(30), CadenceBasis.VENDOR_DOCUMENTED),
            cadence(Provider.OPENAI, window(WindowKind.MONTHLY)),
        )
    }

    @Test
    fun `chatgpt is never learned or projected even from perfectly regular history`() {
        val regular = cadence(Provider.OPENAI, window(WindowKind.WEEKLY), resets(days(0), days(7), days(14), days(21)))
        assertEquals(CadenceKind.STARTS_ON_USE, regular.kind)
        assertEquals(CadenceBasis.VENDOR_DOCUMENTED, regular.basis)
        assertFalse(regular.projectable)
    }

    @Test
    fun `chatgpt credits and custom windows are unknown`() {
        assertEquals(ResetCadence.UNKNOWN, cadence(Provider.OPENAI, window(WindowKind.CREDITS)))
        assertEquals(ResetCadence.UNKNOWN, cadence(Provider.OPENAI, window(WindowKind.CUSTOM)))
    }

    @Test
    fun `perplexity weekly starts on use and research has no reset at all`() {
        assertEquals(
            ResetCadence(CadenceKind.STARTS_ON_USE, week, CadenceBasis.VENDOR_DOCUMENTED),
            cadence(Provider.PERPLEXITY, window(WindowKind.WEEKLY, label = "Computer")),
        )
        val rolling = ResetCadence(CadenceKind.ROLLING_NO_RESET, null, CadenceBasis.VENDOR_DOCUMENTED)
        assertEquals(rolling, cadence(Provider.PERPLEXITY, window(WindowKind.CUSTOM, label = "Deep Research")))
        assertEquals(rolling, cadence(Provider.PERPLEXITY, window(WindowKind.SESSION, label = "RESEARCH queries")))
        // A research quota is rolling even if it was filed as weekly: no reset time exists to count down to.
        assertEquals(rolling, cadence(Provider.PERPLEXITY, window(WindowKind.WEEKLY, label = "Deep research")))
        assertFalse(rolling.projectable)
    }

    @Test
    fun `other perplexity windows are unknown`() {
        assertEquals(ResetCadence.UNKNOWN, cadence(Provider.PERPLEXITY, window(WindowKind.SESSION, label = "Pro searches")))
        assertEquals(ResetCadence.UNKNOWN, cadence(Provider.PERPLEXITY, window(WindowKind.MONTHLY, label = "Labs")))
    }

    // ---- learning (Gemini and Muse weekly) ----

    @Test
    fun `gemini and muse weekly stay unknown until history agrees`() {
        for (provider in listOf(Provider.GOOGLE, Provider.MUSE)) {
            assertEquals(ResetCadence.UNKNOWN, cadence(provider))
            assertEquals(ResetCadence.UNKNOWN, cadence(provider, history = resets(days(0))))
            // Two agreeing values are one delta: not enough to call it a schedule.
            assertEquals(ResetCadence.UNKNOWN, cadence(provider, history = resets(days(0), days(7))))
        }
    }

    @Test
    fun `gemini and muse weekly learn a fixed anchor from three agreeing resets`() {
        for (provider in listOf(Provider.GOOGLE, Provider.MUSE)) {
            val learned = cadence(provider, history = resets(days(0), days(7), days(14)))
            assertEquals(learnedWeekly, learned)
            assertTrue(learned.projectable)
        }
    }

    @Test
    fun `learning tolerates skipped weeks`() {
        assertEquals(learnedWeekly, cadence(Provider.GOOGLE, history = resets(days(0), days(7), days(21))))
        assertEquals(learnedWeekly, cadence(Provider.MUSE, history = resets(days(0), days(14), days(28))))
    }

    @Test
    fun `learning tolerates ten minutes of drift and no more`() {
        assertEquals(
            learnedWeekly,
            cadence(Provider.GOOGLE, history = resets(days(0), days(7).plus(minutes(10)), days(14))),
        )
        assertEquals(
            ResetCadence.UNKNOWN,
            cadence(Provider.GOOGLE, history = resets(days(0), days(7).plus(minutes(11)), days(14).plus(minutes(11)))),
        )
    }

    @Test
    fun `learning rejects deltas that are not whole weeks`() {
        assertEquals(ResetCadence.UNKNOWN, cadence(Provider.GOOGLE, history = resets(days(0), days(6), days(12))))
        assertEquals(ResetCadence.UNKNOWN, cadence(Provider.GOOGLE, history = resets(days(0), days(7), days(7).plus(hours(84)))))
        // A reset that moved backwards a week is not a positive multiple.
        assertEquals(ResetCadence.UNKNOWN, cadence(Provider.MUSE, history = resets(days(14), days(7), days(0))))
    }

    @Test
    fun `learning judges only the two most recent deltas`() {
        assertEquals(learnedWeekly, cadence(Provider.GOOGLE, history = resets(days(0), days(3), days(10), days(17))))
        assertEquals(ResetCadence.UNKNOWN, cadence(Provider.GOOGLE, history = resets(days(0), days(7), days(14), days(16))))
    }

    @Test
    fun `only weekly windows learn`() {
        val regular = resets(days(0), days(7), days(14), days(21))
        assertEquals(ResetCadence.UNKNOWN, cadence(Provider.GOOGLE, window(WindowKind.SESSION), regular))
        assertEquals(ResetCadence.UNKNOWN, cadence(Provider.MUSE, window(WindowKind.MONTHLY), regular))
    }

    @Test
    fun `repeated readings of one reset count once`() {
        // Five readings, two distinct resets: still one delta.
        assertEquals(
            ResetCadence.UNKNOWN,
            cadence(Provider.GOOGLE, history = resets(days(0), days(0), days(0), days(7), days(7))),
        )
        assertEquals(
            learnedWeekly,
            cadence(Provider.GOOGLE, history = resets(days(0), days(0), days(7), days(7), days(14))),
        )
        // Readings a few minutes apart (minute-rounded screens, clock skew) are the same reset.
        assertEquals(
            learnedWeekly,
            cadence(Provider.MUSE, history = resets(days(0), minutes(4), days(7), days(7).plus(minutes(6)), days(14))),
        )
    }

    // ---- downgrade of a documented anchor ----

    @Test
    fun `a documented anchor keeps projecting after one miss`() {
        assertEquals(documentedWeekly, cadence(Provider.ANTHROPIC, history = resets(days(0), days(7), days(7).plus(hours(3)))))
        // Re-reading the moved reset many times is still a single miss.
        assertEquals(
            documentedWeekly,
            cadence(Provider.ANTHROPIC, history = resets(days(0), hours(3), hours(3), hours(3))),
        )
    }

    @Test
    fun `two consecutive misses stop projecting a documented anchor`() {
        val missedTwice = cadence(
            Provider.ANTHROPIC,
            history = resets(days(0), days(7), days(7).plus(hours(3)), days(13)),
        )
        assertEquals(ResetCadence.UNKNOWN, missedTwice)
        assertFalse(missedTwice.projectable)
    }

    @Test
    fun `one bad reading between two on-schedule readings is a single miss`() {
        // A misread later corrected (or an undone import) leaves the outlier mid-history.
        assertEquals(
            documentedWeekly,
            cadence(Provider.ANTHROPIC, history = resets(days(0), days(7), days(7).plus(hours(2)), days(7))),
        )
        // The next real reading lands on schedule after the outlier.
        assertEquals(
            documentedWeekly,
            cadence(Provider.ANTHROPIC, history = resets(days(0), days(7), days(7).plus(hours(2)), days(14))),
        )
        // Two bad readings in a row are still two misses.
        assertEquals(
            ResetCadence.UNKNOWN,
            cadence(Provider.ANTHROPIC, history = resets(days(0), days(7), days(7).plus(hours(2)), days(7).plus(hours(5)), days(14))),
        )
    }

    @Test
    fun `projection resumes once the new anchor repeats`() {
        assertEquals(
            documentedWeekly,
            cadence(Provider.ANTHROPIC, history = resets(days(0), hours(3), hours(3).plus(days(6)), hours(3).plus(days(13)))),
        )
    }

    @Test
    fun `a skipped week is not a miss for a documented anchor`() {
        assertEquals(documentedWeekly, cadence(Provider.ANTHROPIC, history = resets(days(0), days(14), days(35))))
    }

    // ---- date-only readings ----

    @Test
    fun `date-only weekly resets stay learned across a daylight saving change`() {
        // "Resets on October 17 / 24 / 31 / November 7 / 14", each stored as local midnight. US
        // daylight saving ends Nov 1, so midnight moves from 07:00 to 08:00 UTC between them.
        val la = ZoneId.of("America/Los_Angeles")
        val readings = listOf("2026-10-17T07:00:00Z", "2026-10-24T07:00:00Z", "2026-10-31T07:00:00Z", "2026-11-07T08:00:00Z", "2026-11-14T08:00:00Z")
            .map(Instant::parse)
        val muse = window().copy(resetAt = readings.last(), resetTimeShown = false)
        assertEquals(learnedWeekly, CadencePolicy.cadenceFor(Provider.MUSE, muse, readings.take(4), la))
        assertEquals(learnedWeekly, CadencePolicy.cadenceFor(Provider.MUSE, muse, readings, la))
        // A day off is still a miss.
        val dayLate = readings.take(3) + Instant.parse("2026-11-08T08:00:00Z")
        assertEquals(ResetCadence.UNKNOWN, CadencePolicy.cadenceFor(Provider.MUSE, muse, dayLate, la))
        // Readings that showed a time keep exact arithmetic, where an hour is a real move.
        val timed = window().copy(resetAt = readings.last())
        assertEquals(ResetCadence.UNKNOWN, CadencePolicy.cadenceFor(Provider.MUSE, timed, readings.take(4), la))
    }
}
