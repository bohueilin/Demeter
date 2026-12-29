package com.demeter.app

import com.demeter.app.Screens.line
import com.demeter.app.data.ImportCodec
import com.demeter.app.data.ScreenImporter
import com.demeter.app.data.UsageScreenParser
import com.demeter.app.platform.capture.ScreenshotInbox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

/** What the Screenshot Inbox keeps, how it dates a screenshot, and that no screenshot can crash it. */
class ScreenshotInboxRulesTest {

    private val utc = ZoneId.of("UTC")
    private val at = Instant.parse("2026-11-30T17:00:00Z")

    // --- Review keeps parsed values, never someone's words ---

    // A chat that happens to read like a usage screen: "% used" plus the word "resets".
    private val chat = listOf(
        line("I'm at 85% used on the card already", 400, 600),
        line("My lawyer says the settlement resets the deadline to Friday", 500, 660),
    )

    @Test
    fun `a sentence beside a reset word is never stored for Review`() {
        val c = ScreenImporter.analyze(chat, at, utc)!!
        val stored = ImportCodec.encode(ScreenImporter.forReview(c.windows)) + c.needsReviewBecause
        assertFalse(stored, stored.contains("lawyer", ignoreCase = true))
        assertFalse(stored, stored.contains("settlement", ignoreCase = true))
    }

    @Test
    fun `a row label that is a sentence is dropped and never quoted in the reason`() {
        val c = ScreenImporter.analyze(Screens.claudeChat, at, utc)!!
        assertEquals("Some of the text didn't read like a limit.", c.needsReviewBecause)
        assertTrue(ScreenImporter.forReview(c.windows).isEmpty())
    }

    @Test
    fun `a card or account number beside a percentage is never stored for Review`() {
        // A short label passes the word count, but a run of digits is someone's number, not a row name.
        val card = listOf(
            line("Card 4111 1111 1111 1111 85% used", 400, 600),
            line("Limit resets on the 15th", 500, 660),
        )
        val c = ScreenImporter.analyze(card, at, utc)!!
        val stored = ImportCodec.encode(ScreenImporter.forReview(c.windows)) + c.needsReviewBecause
        assertFalse(stored, stored.contains("4111"))
        val account = UsageScreenParser.parse(listOf(line("Acct 1234 567", 190, 320), line("40% used", 800, 320)), at, utc)
        assertTrue(ScreenImporter.forReview(account).isEmpty())
    }

    @Test
    fun `labels naming a model version or a date are still usage rows`() {
        val opus = UsageScreenParser.parse(
            listOf(line("Claude Opus 4.5", 190, 320), line("40% used", 800, 320), line("Resets Fri 9:00 AM", 260, 400)),
            at,
            utc,
        )
        assertEquals(listOf("Claude Opus 4.5"), ScreenImporter.forReview(opus).map { it.label })
        // ChatGPT's "Full reset · Aug 11" rows and every real screen's labels survive too.
        for (screen in listOf(Screens.chatgpt, Screens.claude, Screens.gemini, Screens.geminiUk, Screens.perplexity)) {
            val windows = UsageScreenParser.parse(screen, at, utc)
            assertTrue(windows.isNotEmpty())
            assertEquals(windows.map { it.label }, ScreenImporter.forReview(windows).map { it.label })
        }
    }

    @Test
    fun `real reset lines and labels are kept for Review`() {
        val kept = ScreenImporter.forReview(UsageScreenParser.parse(Screens.claude, at, utc))
        assertEquals(listOf("Current session", "All models", "Fable only"), kept.map { it.label })
        assertEquals(listOf("Resets in 58 min", "Resets Tue 10:59 AM", "You haven't used Fable yet"), kept.map { it.resetText })
        val misread = UsageScreenParser.parse(
            listOf(line("Weekly limit", 190, 320), line("40% used", 800, 320), line("Resets Thursday at 3:0O PM", 260, 400)),
            at,
            utc,
        )
        assertEquals("Resets Thursday at 3:0O PM", ScreenImporter.forReview(misread).single().resetText)
    }

    // --- When a screenshot was taken ---

    private val local = ZoneId.of("America/Los_Angeles")
    private val tenAm = Instant.parse("2026-11-30T18:00:00Z") // 10:00 in Los Angeles

    @Test
    fun `the time in a screenshot's name dates it, not a later edit`() {
        val edited = tenAm.plusSeconds(3 * 3600 + 30 * 60).toEpochMilli()
        val capture = ScreenImporter.captureOf("Screenshot_20261130-100000_Claude.png", edited, null, local)
        assertEquals(tenAm, capture.at)
        assertTrue(capture.changedLater)
    }

    @Test
    fun `a screenshot saved as it was taken is not treated as edited`() {
        val saved = tenAm.plusMillis(1_400).toEpochMilli()
        val capture = ScreenImporter.captureOf("Screenshot_20261130-100000.png", saved, null, local)
        assertEquals(tenAm, capture.at)
        assertFalse(capture.changedLater)
        // Other makers' names: "Screenshot_2026-11-30-10-00-00-123_com.android.chrome.jpg".
        assertEquals(tenAm, ScreenImporter.captureOf("Screenshot_2026-11-30-10-00-00-123_com.x.jpg", saved, null, local).at)
        // Pixel cameras name photos in UTC.
        assertEquals(tenAm, ScreenImporter.captureOf("PXL_20261130_180000123.jpg", saved, null, local).at)
    }

    @Test
    fun `without a time in its name a screenshot is dated by the earliest modified time seen`() {
        val first = tenAm.toEpochMilli()
        val later = tenAm.plusSeconds(7200).toEpochMilli()
        assertEquals(tenAm, ScreenImporter.captureOf("usage.png", first, null, local).at)
        val reread = ScreenImporter.captureOf("usage.png", later, first, local)
        assertEquals(tenAm, reread.at)
        assertTrue(reread.changedLater)
    }

    @Test
    fun `a name with an impossible time falls back to the modified time`() {
        val saved = tenAm.toEpochMilli()
        assertEquals(tenAm, ScreenImporter.captureOf("Screenshot_20261340-256199.png", saved, null, local).at)
    }

    @Test
    fun `a date still to come is not believed`() {
        val now = tenAm
        fun taken(at: Instant) = ScreenImporter.believed(ScreenImporter.Capture(at, changedLater = false), now)
        assertNull(taken(now.plusSeconds(8 * 3600)))
        // A clock a little ahead never makes a number newer than now.
        assertEquals(now, taken(now.plusSeconds(120))?.at)
        assertEquals(now.minusSeconds(60), taken(now.minusSeconds(60))?.at)
    }

    // --- No screenshot can crash a pass ---

    @Test
    fun `an absurd screen age goes to Review instead of crashing`() {
        val ancient = Screens.gemini.map {
            if (it.text == "Updated just now") line("Updated 999999999999 days ago", 180, 520) else it
        }
        val c = ScreenImporter.analyze(ancient, at, utc)
        assertNotNull(c)
        assertNotNull(c!!.needsReviewBecause)
    }

    @Test
    fun `an absurd relative reset reads as no reset instead of crashing`() {
        val w = UsageScreenParser.parse(
            listOf(line("Weekly limit", 190, 320), line("40% used", 800, 320), line("Resets in 999999999999 days", 260, 400)),
            at,
            utc,
        ).single()
        assertNull(w.resetAt)
        assertNotNull(ScreenImporter.analyze(Screens.claude.map {
            if (it.text == "Resets in 58 min") line("Resets in 999999999999 days", 160, 434) else it
        }, at, utc)!!.needsReviewBecause)
    }

    // --- The ledger key ---

    @Test
    fun `the ledger key is an HMAC-SHA256 of the file id`() {
        // RFC 4231, test case 2.
        assertEquals(
            "5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843",
            ScreenshotInbox.ledgerKey("what do ya want for nothing?", "Jefe".toByteArray()),
        )
    }

    @Test
    fun `without the secret the ledger key can't be matched to a file`() {
        val id = "primary:Pictures/Screenshots/Screenshot_20261130-100000_Signal.png"
        val one = ScreenshotInbox.ledgerKey(id, ByteArray(32) { 1 })
        assertEquals(one, ScreenshotInbox.ledgerKey(id, ByteArray(32) { 1 }))
        assertNotEquals(one, ScreenshotInbox.ledgerKey(id, ByteArray(32) { 2 }))
        val plainSha256 = java.security.MessageDigest.getInstance("SHA-256").digest(id.toByteArray())
            .joinToString("") { "%02x".format(it) }
        assertNotEquals(plainSha256, one)
    }

    @Test
    fun `rows written by 2_0_0 are found under its plain SHA-256 key`() {
        // FIPS 180-2, "abc". Missing these rows after the upgrade would read every file again,
        // bringing back undone imports and discarded Review items.
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            ScreenshotInbox.legacyLedgerKey("abc"),
        )
    }

    @Test
    fun `the one-time tidy leaves no plain SHA-256 row and keeps every row a listed file has`() {
        val secret = ByteArray(32) { 7 }
        val key = { id: String -> ScreenshotInbox.ledgerKey(id, secret) }
        val legacy = ScreenshotInbox::legacyLedgerKey
        val dir = "primary:Pictures/Screenshots/"
        val listedOld = dir + "Screenshot_20261128-090000_Claude.png" // read by 2.0.0, still there
        val listedNew = dir + "Screenshot_20261130-100000_Chrome.png" // read since
        val both = dir + "Screenshot_20261129-090000_Gemini.png" // a downgrade left both rows
        val deletedOld = dir + "Screenshot_20261127-090000_Bank.png" // read by 2.0.0, deleted since
        val deletedNew = dir + "Screenshot_20261129-120000_Signal.png" // read since, deleted since
        val rows = setOf(legacy(listedOld), key(listedNew), legacy(both), key(both), legacy(deletedOld), key(deletedNew))

        val plan = ScreenshotInbox.tidyPlan(rows, listOf(listedOld, listedNew, both, dir + "Screenshot_new.png"), key)

        assertEquals(mapOf(legacy(listedOld) to key(listedOld)), plan.rekey)
        assertEquals(setOf(legacy(both), legacy(deletedOld), key(deletedNew)), plan.drop)
        val after = rows - plan.drop - plan.rekey.keys + plan.rekey.values
        assertEquals(setOf(key(listedOld), key(listedNew), key(both)), after)
        // A second run finds nothing to do.
        val again = ScreenshotInbox.tidyPlan(after, listOf(listedOld, listedNew, both), key)
        assertTrue(again.rekey.isEmpty() && again.drop.isEmpty())
    }
}
