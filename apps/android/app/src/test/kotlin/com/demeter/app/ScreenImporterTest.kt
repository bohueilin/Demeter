package com.demeter.app

import com.demeter.app.Screens.line
import com.demeter.app.data.ScreenClassifier.Confidence.HIGH
import com.demeter.app.data.ScreenClassifier.Confidence.LOW
import com.demeter.app.data.ScreenImporter
import com.demeter.app.platform.OcrLine
import com.demeter.domain.model.Provider
import com.demeter.domain.model.WindowKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

class ScreenImporterTest {

    private val utc = ZoneId.of("UTC")

    private fun analyze(lines: List<OcrLine>, capturedAt: String, zone: ZoneId = utc) =
        ScreenImporter.analyze(lines, Instant.parse(capturedAt), zone)

    private fun assertAutomatic(provider: Provider, candidate: ScreenImporter.Candidate?) {
        assertNotNull(candidate)
        assertNull("review reason", candidate!!.needsReviewBecause)
        assertEquals(provider, candidate.provider)
        assertEquals(HIGH, candidate.confidence)
    }

    private fun reasonFor(lines: List<OcrLine>, capturedAt: String, zone: ZoneId = utc): String? =
        analyze(lines, capturedAt, zone)!!.needsReviewBecause

    // --- Applied without a person ---

    @Test
    fun claudeScreenAppliesOnItsOwn() {
        val c = analyze(Screens.claude, "2026-07-13T18:00:00Z")
        assertAutomatic(Provider.ANTHROPIC, c)
        assertEquals(listOf("Current session", "All models", "Fable only"), c!!.windows.map { it.label })
    }

    @Test
    fun relativeResetCountsFromCaptureNotFromScanning() {
        val capturedAt = Instant.parse("2026-07-10T08:00:00Z")
        val session = ScreenImporter.analyze(Screens.claude, capturedAt, utc)!!.windows[0]
        assertEquals(capturedAt.plus(Duration.ofMinutes(58)), session.resetAt)
    }

    @Test
    fun geminiScreensApplyOnTheirOwn() {
        assertAutomatic(Provider.GOOGLE, analyze(Screens.gemini, "2026-07-20T10:03:00Z"))

        val london = ZoneId.of("Europe/London")
        val uk = analyze(Screens.geminiUk, "2026-08-20T18:02:00Z", london)
        assertAutomatic(Provider.GOOGLE, uk)
        assertEquals(Instant.parse("2026-08-20T22:30:00Z"), uk!!.windows[0].resetAt) // 23:30 BST
        assertEquals(Instant.parse("2026-08-27T09:18:00Z"), uk.windows[1].resetAt)   // 27 Aug 10:18 BST
    }

    @Test
    fun perplexityScreenAppliesOnItsOwn() {
        val c = analyze(Screens.perplexity, "2026-11-30T17:00:00Z", ZoneId.of("America/New_York"))
        assertAutomatic(Provider.PERPLEXITY, c)
        assertEquals(63, c!!.windows.single().remainingPercent)
        assertEquals(Instant.parse("2026-12-03T20:00:00Z"), c.windows.single().resetAt) // Thu 3:00 PM EST
    }

    @Test
    fun museScreenAppliesOnItsOwnWithADateOnlyReset() {
        val c = analyze(Screens.muse, "2026-10-27T19:00:00Z", ZoneId.of("America/Los_Angeles"))
        assertAutomatic(Provider.MUSE, c)
        assertFalse(c!!.windows.single().resetTimeShown)
    }

    @Test
    fun dottedAmPmAppliesAtTheRightHalfOfTheDay() {
        val dotted = Screens.gemini.map {
            when (it.text) {
                "Resets at 11:24 PM" -> line("Resets at 11:24 p.m.", 190, 700)
                "Resets July 26 at 5:24 PM" -> line("Resets Dec 2 at 5:24 p.m.", 215, 875)
                else -> it
            }
        }
        val c = analyze(dotted, "2026-11-30T10:03:00Z")
        assertAutomatic(Provider.GOOGLE, c)
        assertEquals(Instant.parse("2026-11-30T23:24:00Z"), c!!.windows[0].resetAt)
        assertEquals(Instant.parse("2026-12-02T17:24:00Z"), c.windows[1].resetAt)
    }

    @Test
    fun theScreensOwnAgeDatesTheEvidence() {
        val capturedAt = Instant.parse("2026-08-20T18:02:00Z")
        val c = ScreenImporter.analyze(Screens.geminiUk, capturedAt, ZoneId.of("Europe/London"))
        assertAutomatic(Provider.GOOGLE, c)
        assertEquals(capturedAt.minus(Duration.ofMinutes(3)), c!!.observedAt) // "Updated 3 min ago"

        val capturedClaude = Instant.parse("2026-07-13T18:00:00Z")
        assertEquals(capturedClaude, ScreenImporter.analyze(Screens.claude, capturedClaude, utc)!!.observedAt)
    }

    // --- Not usage screens: nothing at all ---

    @Test
    fun lookAlikesGiveNothing() {
        listOf(Screens.battery, Screens.storage, Screens.chatBubble, Screens.shopping, Screens.statusBarOnly)
            .forEach { assertNull(analyze(it, "2026-07-13T18:00:00Z")) }
    }

    @Test
    fun screenshotsOfDemeterItselfGiveNothing() {
        Screens.demeterOwn.forEachIndexed { i, screen ->
            assertNull("screen #$i: ${screen.first().text}", analyze(screen, "2026-11-30T17:00:00Z"))
        }
    }

    @Test
    fun codexScreenAppliesWithItsFiveHourWindowAsASession() {
        val c = analyze(Screens.codex, "2026-11-30T14:00:00Z")
        assertAutomatic(Provider.OPENAI, c)
        assertEquals(
            listOf(WindowKind.SESSION, WindowKind.WEEKLY),
            c!!.windows.map { it.kind },
        )
    }

    @Test
    fun aFiveHourResetDaysAwayGoesToReview() {
        // Two days out is fine for a weekly window but impossible for a 5-hour one: a misread.
        val misread = Screens.codex.map { if (it.text == "Resets 3:50 PM") line("Resets Dec 2, 2026 3:50 PM", 190, 470) else it }
        assertEquals(
            "The reset date for 5 hour usage limit looks too far away to be right.",
            reasonFor(misread, "2026-11-30T14:00:00Z"),
        )
    }

    @Test
    fun aFiveHourResetTimeThePageHadAlreadyPassedGoesToReview() {
        // A Codex tab left open: at 4:00 PM it still says "Resets 3:50 PM". A time alone rolls to
        // tomorrow, almost a day off for a 5-hour window, so its 62% is last cycle's figure.
        assertEquals(
            "The reset date for 5 hour usage limit looks too far away to be right.",
            reasonFor(Screens.codex, "2026-11-30T16:00:00Z"),
        )
        // The same page while its reset is still ahead applies on its own.
        assertNull(reasonFor(Screens.codex, "2026-11-30T15:45:00Z"))
    }

    // --- Usage screens a person should look at first ---

    @Test
    fun unknownAppGoesToReview() {
        val c = analyze(Screens.unbrandedWeekly, "2026-07-13T18:00:00Z")!!
        assertNull(c.provider)
        assertEquals(LOW, c.confidence)
        assertEquals(40, c.windows.single().usedPercent)
        assertEquals("Couldn't tell which tool this is from.", c.needsReviewBecause)
    }

    @Test
    fun weakEvidenceGoesToReviewWithTheBestGuess() {
        val c = analyze(Screens.unbrandedWeekly + line("Claude", 200, 150), "2026-07-13T18:00:00Z")!!
        assertEquals(Provider.ANTHROPIC, c.provider)
        assertEquals("This looks like Claude, but Demeter isn't sure.", c.needsReviewBecause)
    }

    @Test
    fun noReadableRowsGoesToReview() {
        val farFromAnyLabel = listOf(
            line("Claude", 200, 100),
            line("Plan usage limits", 220, 200),
            line("84% used", 780, 1000),
            line("Resets in 58 min", 160, 1080),
        )
        assertEquals("Couldn't read any limits in this picture.", reasonFor(farFromAnyLabel, "2026-07-13T18:00:00Z"))
    }

    @Test
    fun duplicateLabelsGoToReview() {
        val twoWeeklyRows = Screens.perplexity + listOf(
            line("Weekly limit", 190, 800),
            line("20% left", 800, 800),
            line("Resets Friday at 3:00 PM", 260, 880),
        )
        assertEquals(
            "Two limits are both called Weekly limit.",
            reasonFor(twoWeeklyRows, "2026-11-30T17:00:00Z", ZoneId.of("America/New_York")),
        )
    }

    @Test
    fun resetOnlyRowsGoToReview() {
        // ChatGPT's "Full reset · Expires" entries are dates with nothing to measure.
        assertEquals(
            "No percentage shown for Full reset · Aug 11.",
            reasonFor(Screens.chatgptWithWeeklyReset, "2026-07-15T11:01:00Z"),
        )
    }

    @Test
    fun percentageWithoutUsedOrLeftGoesToReview() {
        val bare = Screens.claude.map { if (it.text == "84% used") line("84%", 780, 345) else it }
        assertEquals(
            "Couldn't tell whether the 84% for Current session is used or left.",
            reasonFor(bare, "2026-07-13T18:00:00Z"),
        )
    }

    @Test
    fun unreadableResetGoesToReview() {
        val misread = Screens.perplexity.map {
            if (it.text.startsWith("Resets")) line("Resets Thursday at 3:0O PM", 260, 600) else it
        }
        assertEquals(
            "Couldn't read the reset time for Weekly limit.",
            reasonFor(misread, "2026-11-30T17:00:00Z", ZoneId.of("America/New_York")),
        )
    }

    @Test
    fun resetAlreadyPastAtCaptureGoesToReview() {
        // Captured the day after Gemini's weekly reset: the screen was stale.
        assertEquals(
            "The reset time for Weekly limit had already passed when this screenshot was taken.",
            reasonFor(Screens.gemini, "2026-07-27T10:00:00Z"),
        )
    }

    @Test
    fun dateOnlyResetOnTheCaptureDayGoesToReview() {
        assertEquals(
            "Weekly limit resets today, but the screen didn't show the time.",
            reasonFor(Screens.muse, "2026-10-31T16:00:00Z", ZoneId.of("America/Los_Angeles")),
        )
    }

    @Test
    fun resetTooFarForTheWindowGoesToReview() {
        // A weekly limit cannot reset 26 days out: the date was misread.
        assertEquals(
            "The reset date for Weekly limit looks too far away to be right.",
            reasonFor(Screens.gemini, "2026-06-30T10:00:00Z"),
        )
    }

    @Test
    fun anotherAppListingClaudeModelsGoesToReview() {
        assertEquals(
            "This looks like Claude, but Demeter isn't sure.",
            reasonFor(Screens.resellerUsage, "2026-11-30T17:00:00Z"),
        )
    }

    @Test
    fun aSentenceInAChatGoesToReview() {
        // The reason is stored while the screenshot waits, so it never quotes the sentence.
        assertEquals(
            "Some of the text didn't read like a limit.",
            reasonFor(Screens.claudeChat, "2026-11-30T17:00:00Z"),
        )
    }

    @Test
    fun numbersTheScreenSaysAreOldAreDatedFromThenAndAResetSinceGoesToReview() {
        // Gemini fetched these 40 minutes before the screenshot, before its 11:24 PM reset.
        val stale = Screens.gemini.map { if (it.text == "Updated just now") line("Updated 40 min ago", 180, 520) else it }
        val c = analyze(stale, "2026-07-20T23:30:00Z")!!
        assertEquals(Instant.parse("2026-07-20T22:50:00Z"), c.observedAt)
        assertEquals(Instant.parse("2026-07-20T23:24:00Z"), c.windows[0].resetAt)
        assertEquals(
            "The reset time for Current usage had already passed when this screenshot was taken.",
            c.needsReviewBecause,
        )
    }

    @Test
    fun claudesWebPageDatesItselfInItsOwnWords() {
        val capturedAt = Instant.parse("2026-07-13T18:00:00Z")
        fun observed(age: String) = ScreenImporter.analyze(Screens.claude + line(age, 200, 1100), capturedAt, utc).also {
            assertAutomatic(Provider.ANTHROPIC, it)
        }!!.observedAt
        assertEquals(capturedAt, observed("Last updated: just now"))
        assertEquals(capturedAt, observed("Last updated: less than a minute ago"))
        assertEquals(capturedAt.minus(Duration.ofMinutes(4)), observed("Last updated: 4 minutes ago"))
        assertEquals(capturedAt, observed("Last updated just now")) // OCR lost the colon
        // An hour later its "Resets in 58 min" has passed, so a person should look.
        val hourOld = ScreenImporter.analyze(Screens.claude + line("Last updated: about 1 hour ago", 200, 1100), capturedAt, utc)!!
        assertEquals(capturedAt.minus(Duration.ofHours(1)), hourOld.observedAt)
        assertEquals("The reset time for Current session had already passed when this screenshot was taken.", hourOld.needsReviewBecause)
    }

    @Test
    fun anUnreadableScreenAgeGoesToReview() {
        val vague = Screens.gemini.map { if (it.text == "Updated just now") line("Updated yesterday", 180, 520) else it }
        assertEquals(
            "Couldn't tell how old these numbers are.",
            reasonFor(vague, "2026-07-20T10:03:00Z"),
        )
    }

    @Test
    fun aResetGivenOnlyInDaysGoesToReview() {
        val roughly = Screens.perplexity.map {
            if (it.text.startsWith("Resets")) line("Resets in 2 days", 260, 600) else it
        }
        val c = analyze(roughly, "2026-11-30T17:00:00Z", ZoneId.of("America/New_York"))!!
        assertEquals("The screen only said roughly when Weekly limit resets.", c.needsReviewBecause)
        // What Review offers is the day alone, at its local midnight: no clock time is made up.
        val w = c.windows.single()
        assertEquals(Instant.parse("2026-12-02T05:00:00Z"), w.resetAt) // Wed Dec 2, 00:00 EST
        assertFalse(w.resetTimeShown)
    }

    @Test
    fun reviewCandidatesKeepWhatWasRead() {
        val c = analyze(Screens.chatgptWithWeeklyReset, "2026-07-15T11:01:00Z")!!
        assertEquals(Provider.OPENAI, c.provider)
        assertEquals(HIGH, c.confidence)
        assertEquals(3, c.windows.size)
        assertTrue(c.needsReviewBecause!!.isNotBlank())
    }
}
