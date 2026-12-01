package com.demeter.app

import com.demeter.app.Screens.line
import com.demeter.app.data.ScreenClassifier.Confidence.HIGH
import com.demeter.app.data.ScreenClassifier.Confidence.LOW
import com.demeter.app.data.ScreenImporter
import com.demeter.app.platform.OcrLine
import com.demeter.domain.model.Provider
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

    // --- Not usage screens: nothing at all ---

    @Test
    fun lookAlikesGiveNothing() {
        listOf(Screens.battery, Screens.storage, Screens.chatBubble, Screens.shopping, Screens.statusBarOnly)
            .forEach { assertNull(analyze(it, "2026-07-13T18:00:00Z")) }
    }

    // --- Usage screens a person should look at first ---

    @Test
    fun unknownAppGoesToReview() {
        val c = analyze(Screens.unbrandedWeekly, "2026-07-13T18:00:00Z")!!
        assertNull(c.provider)
        assertEquals(LOW, c.confidence)
        assertEquals(40, c.windows.single().usedPercent)
        assertEquals("Couldn't tell which app this usage screen is from.", c.needsReviewBecause)
    }

    @Test
    fun weakEvidenceGoesToReviewWithTheBestGuess() {
        val c = analyze(Screens.unbrandedWeekly + line("Claude", 200, 150), "2026-07-13T18:00:00Z")!!
        assertEquals(Provider.ANTHROPIC, c.provider)
        assertEquals("This looks like Claude, but not clearly enough to apply on its own.", c.needsReviewBecause)
    }

    @Test
    fun noReadableRowsGoesToReview() {
        val farFromAnyLabel = listOf(
            line("Claude", 200, 100),
            line("Plan usage limits", 220, 200),
            line("84% used", 780, 1000),
            line("Resets in 58 min", 160, 1080),
        )
        assertEquals("Couldn't read any usage rows on this screen.", reasonFor(farFromAnyLabel, "2026-07-13T18:00:00Z"))
    }

    @Test
    fun duplicateLabelsGoToReview() {
        val twoWeeklyRows = Screens.perplexity + listOf(
            line("Weekly limit", 190, 800),
            line("20% left", 800, 800),
            line("Resets Friday at 3:00 PM", 260, 880),
        )
        assertEquals(
            "Two rows are both called Weekly limit.",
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
            "The reset for Weekly limit is further off than a weekly window allows.",
            reasonFor(Screens.gemini, "2026-06-30T10:00:00Z"),
        )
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
