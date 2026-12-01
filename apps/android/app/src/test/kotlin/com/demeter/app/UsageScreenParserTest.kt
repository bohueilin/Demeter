package com.demeter.app

import com.demeter.app.Screens.line
import com.demeter.app.data.UsageScreenParser
import com.demeter.app.platform.OcrLine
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

/**
 * OCR layouts shared by the parser, classifier and importer tests. Claude, ChatGPT and Gemini
 * replay real screens; Perplexity, Muse and the UK-locale Gemini screen are built from each
 * app's own wording; the look-alikes at the end must never import.
 */
internal object Screens {
    fun line(text: String, cx: Int, cy: Int) =
        OcrLine(text, left = cx - 60, top = cy - 20, right = cx + 60, bottom = cy + 20)

    // Claude "Usage": two columns, each row's label (left) pairs with a "% used" (right), a reset
    // line beneath, and a status bar / section header that must be ignored.
    val claude = listOf(
        line("6:01 W X", 200, 65),               // status bar — ignored
        line("Usage", 450, 197),                 // title — ignored
        line("Current session", 220, 345),
        line("84% used", 780, 345),
        line("Resets in 58 min", 160, 434),
        line("Weekly limits", 150, 531),         // section header — ignored
        line("All models", 180, 628),
        line("24% used", 780, 628),
        line("Resets Tue 10:59 AM", 200, 717),
        line("Fable only", 150, 830),
        line("0% used", 780, 830),
        line("You haven't used Fable yet", 240, 920),
    )

    // ChatGPT screen where the weekly limit shows its OWN reset ("Resets Jul 21, 2026 3:50 PM").
    val chatgptWithWeeklyReset = listOf(
        line("11:01", 200, 65),
        line("Usage Limits", 200, 810),
        line("Weekly usage limit", 250, 1140),
        line("99% remaining", 760, 1140),
        line("Resets Jul 21, 2026 3:50 PM", 260, 1226),
        line("Usage limit resets", 220, 1350),
        line("Full reset", 130, 1450),
        line("Expires 8/11", 150, 1491),
        line("Full reset", 130, 1567),
        line("Expires 8/12", 150, 1628),
    )

    // ChatGPT usage screen: one "Weekly usage limit % remaining" + a resets list.
    val chatgpt = listOf(
        line("7:23 X", 200, 65),                  // status bar — ignored
        line("Usage Limits", 200, 810),           // section title
        line("Track usage within plan limits", 250, 855),
        line("Usage", 120, 990),                  // title — ignored
        line("Weekly usage limit", 250, 1165),
        line("100% remaining", 760, 1165),        // "% remaining", not "used"
        line("Usage limit resets", 220, 1335),
        line("Full reset", 130, 1435),
        line("Expires 8/11", 150, 1476),
        line("Full reset", 130, 1552),
        line("Expires 8/12", 150, 1613),
    )

    // Real OCR often merges the label and value into ONE line for a wide row.
    val chatgptCombined = listOf(
        line("7:23 X", 200, 65),
        line("Usage Limits", 200, 810),
        line("Weekly usage limit 100% remaining", 450, 1165),   // label + value on one line
        line("Usage limit resets", 220, 1335),
        line("Full reset", 130, 1435),
        line("Expires 8/11", 150, 1476),
        line("Full reset", 130, 1552),
        line("Expires 8/12", 150, 1613),
    )

    // Gemini "Usage limits" screen: "Current usage 11% used / Resets at 11:24 PM" and
    // "Weekly limit 9% used / Resets July 26 at 5:24 PM". Note the singular "Weekly limit" label.
    val gemini = listOf(
        line("10:03", 150, 65),
        line("Usage limits", 200, 300),      // header (ends in "limits") — dropped
        line("PRO", 430, 300),
        line("Updated just now", 180, 520),
        line("Current usage", 200, 620),
        line("11% used", 780, 620),
        line("Resets at 11:24 PM", 190, 700),
        line("Weekly limit", 150, 810),
        line("9% used", 780, 825),
        line("Resets July 26 at 5:24 PM", 215, 875),
        line("Get 5x more usage with AI Ultra", 280, 990),
        line("$99.99/month", 145, 1035),
    )

    // Gemini in a UK locale, from the app's strings "%d%% used", "Resets at %s",
    // "Resets %s at %s" and "Updated %d min ago": 24-hour clock, day-first dates.
    val geminiUk = listOf(
        line("19:02", 150, 65),
        line("Usage limits", 200, 300),
        line("Updated 3 min ago", 190, 420),
        line("Current usage", 200, 520),
        line("40% used", 780, 520),
        line("Resets at 23:30", 190, 600),
        line("Weekly limit", 150, 710),
        line("12% used", 780, 710),
        line("Resets 27 Aug at 10:18", 215, 790),
    )

    // Perplexity's Usage page: the Computer weekly bar, reported as percent LEFT.
    val perplexity = listOf(
        line("9:41", 150, 65),
        line("Usage", 200, 200),
        line("Included in Pro", 220, 320),
        line("Computer", 170, 430),
        line("Weekly limit", 190, 520),
        line("63% left", 800, 520),
        line("Resets Thursday at 3:00 PM", 260, 600),
    )

    // Muse's usage rows as described: nothing on them names the app, and the reset has no time.
    val museUnbranded = listOf(
        line("9:41", 150, 65),
        line("Usage", 200, 200),
        line("Weekly limit", 190, 320),
        line("37% used", 800, 320),
        line("Weekly limit resets on October 31", 330, 400),
    )

    // The same rows inside Muse, which names itself and offers extra tokens.
    val muse = museUnbranded + listOf(
        line("Muse", 120, 140),
        line("Additional tokens", 220, 520),
    )

    // A usage screen with nothing that says whose it is.
    val unbrandedWeekly = listOf(
        line("Weekly limit", 190, 320),
        line("40% used", 800, 320),
        line("Resets Fri 9:00 AM", 230, 400),
    )

    val battery = listOf(
        line("10:03", 150, 65),
        line("84%", 980, 65),
        line("Battery", 200, 250),
        line("84%", 200, 400),
        line("About 1 day left", 260, 470),
        line("Battery usage", 220, 650),
        line("Charging optimization", 260, 950),
        line("Limit to 80%", 220, 1010),
    )

    val storage = listOf(
        line("10:03", 150, 65),
        line("Storage", 200, 250),
        line("62% used", 200, 400),
        line("159 GB of 256 GB", 260, 470),
        line("Apps", 150, 620),
        line("48 GB", 900, 620),
        line("Free up space", 230, 900),
    )

    val chatBubble = listOf(
        line("10:03", 150, 65),
        line("Alex", 300, 180),
        line("50% off sale resets Monday", 400, 600),
        line("Want to go?", 300, 680),
        line("Message", 300, 1900),
    )

    val shopping = listOf(
        line("10:03", 150, 65),
        line("Wireless Earbuds Pro", 300, 400),
        line("\$49.99", 150, 480),
        line("Save 40%", 300, 480),
        line("Limited time deal", 220, 540),
        line("Only 3 left in stock", 240, 600),
        line("Add to cart", 300, 800),
    )

    val statusBarOnly = listOf(
        line("10:03", 150, 65),
        line("5G", 850, 65),
        line("84%", 980, 65),
    )

    // Demeter's own screens show its own numbers, possibly projected or stale: never a provider's.
    val demeterImport = listOf(
        line("Import 3 windows", 250, 200),
        line("Current session", 220, 345),
        line("84% used · 16% left", 260, 395),
        line("Resets Nov 30, 2026 5:58 PM · in 58m", 330, 440),
        line("All models", 180, 560),
        line("24% used · 76% left", 260, 610),
        line("Resets Dec 1, 2026 10:59 AM · in 17h 59m", 340, 655),
        line("Fable only", 150, 775),
        line("0% used · 100% left", 260, 825),
        line("You haven't used Fable yet", 240, 870),
        line("Save 3 windows", 450, 1000),
    )

    // An account screen scrolled past its buttons: only the row formats give it away.
    val demeterAccount = listOf(
        line("Work", 200, 150),
        line("Claude", 200, 190),
        line("Current session", 200, 400),
        line("Session · Screenshot", 220, 440),
        line("16% left", 200, 500),
        line("Resets Nov 30, 2026 5:58 PM · in 58m", 330, 560),
        line("Use soon", 150, 620),
        line("Stale · Updated 3d ago", 400, 620),
        line("All models", 200, 760),
        line("Weekly · Screenshot", 220, 800),
        line("76% left", 200, 860),
        line("Resets Dec 1, 2026 10:59 AM · in 17h 59m", 340, 920),
    )

    val demeterToday = listOf(
        line("Today · Monday, November 30", 300, 150),
        line("Work", 150, 300),
        line("Claude", 150, 340),
        line("Current session", 400, 430),
        line("16%", 150, 450),
        line("Resets Nov 30, 5:58 PM", 420, 470),
        line("In 58m", 360, 500),
        line("Updated 3m ago", 200, 600),
        line("All models 76% left · Fable only 100% left", 350, 650),
        line("Screenshot · 3 windows · Reminders off", 350, 700),
    )

    // Review lists the very numbers Demeter refused to apply, one "• label: … · resets …" per row.
    val demeterReview = listOf(
        line("Review screenshots", 300, 150),
        line("Claude usage screen", 300, 300),
        line("Usage as of 3m ago", 260, 340),
        line("This looks like Claude, but not clearly enough to apply on its own.", 500, 400),
        line("• Current session: 16% left · resets Nov 30, 2026 5:58 PM", 520, 470),
        line("• All models: 76% left · resets Dec 1, 2026 10:59 AM", 500, 510),
        line("• Fable only: 100% left · You haven't used Fable yet", 480, 550),
        line("Apply to", 150, 620),
        line("Work", 150, 680),
        line("Not Claude? Show all accounts", 330, 740),
        line("Apply", 130, 820),
        line("Add as new Claude account", 400, 820),
        line("Discard", 650, 820),
    )

    // Only the Review rows, with OCR dropping each bullet and colon: the labels then read
    // exactly like Claude's own rows.
    val demeterReviewRowsOnly = listOf(
        line("Claude usage screen", 300, 300),
        line("Current session 16% left · resets Nov 30, 2026 5:58 PM", 520, 470),
        line("All models 76% left · resets Dec 1, 2026 10:59 AM", 500, 510),
        line("Fable only 100% left · You haven't used Fable yet", 480, 550),
    )

    // The same rows when OCR also loses the small "·" between figure and reset, or reads it as "-".
    val demeterReviewRowsMangled = listOf(
        line("Current session 16% left resets Nov 30, 2026 5:58 PM", 520, 470),
        line("All models 76% left - resets Dec 1, 2026 10:59 AM", 500, 510),
    )

    val demeterCompare = listOf(
        line("Compare", 200, 150),
        line("Work", 250, 300),
        line("Claude", 250, 340),
        line("Open", 800, 320),
        line("76%", 160, 450),
        line("left", 160, 490),
        line("All models", 400, 420),
        line("Resets Dec 1, 2026 10:59 AM", 450, 460),
        line("in 17h 59m", 380, 500),
        line("Healthy", 360, 560),
        line("Updated just now", 400, 610),
        line("Reminders on", 380, 660),
    )

    val demeterCapture = listOf(
        line("Automatic capture", 250, 150),
        line("Demeter can keep itself up to date. Everything here runs on this phone or your own", 500, 250),
        line("Screenshots", 200, 350),
        line("Watching Pictures/Screenshots", 300, 400),
        line("Last checked 5m ago · 2 imported this week", 350, 450),
        line("Apply sure matches by themselves", 330, 520),
        line("Check now", 200, 600),
        line("1 screenshot imported", 250, 650),
        line("Review 1 screenshot", 250, 720),
    )

    // A home screen with the widget on it.
    val demeterWidget = listOf(
        line("9:41", 150, 65),
        line("Demeter", 150, 300),
        line("+2 more", 800, 300), // hidden accounts, counted on the title line
        line("Work", 150, 350),
        line("42% left", 800, 350),
        line("Resets Tue 11:00 AM", 230, 390),
        line("as of 9:14 AM", 780, 390),
        line("Personal", 160, 450),
        line("Reset", 800, 450),
        line("Reset passed · check usage", 260, 490),
        line("as of Nov 24", 780, 490),
    )

    // A narrow widget: the title is cut to "Deme…" and the nickname is the app's name.
    val demeterWidgetTitleCut = listOf(
        line("Deme…", 120, 300),
        line("Claude", 150, 350),
        line("42% left", 800, 350),
        line("Resets Tue 11:00 AM", 230, 390),
        line("as of 9:14 AM", 780, 390),
    )

    // The widget's one-line rows, age before the figure, with no title in the screenshot at all.
    val demeterWidgetCompact = listOf(
        line("ChatGPT", 150, 350),
        line("as of Nov 24 · 42% left", 700, 350),
        line("Resets Thu 3:50 PM", 230, 390),
    )

    /** Every Demeter screen that shows usage numbers, as the Screenshot Inbox might read it. */
    val demeterOwn = listOf(
        demeterImport, demeterAccount, demeterToday, demeterReview, demeterReviewRowsOnly,
        demeterReviewRowsMangled, demeterCompare, demeterCapture, demeterWidget,
        demeterWidgetTitleCut, demeterWidgetCompact,
    )

    // Codex's usage page (chatgpt.com/codex/settings/usage): a 5-hour window above the weekly one.
    val codex = listOf(
        line("2:00", 150, 65),
        line("Codex", 200, 200),
        line("Usage", 200, 260),
        line("5 hour usage limit", 230, 400),
        line("62% remaining", 780, 400),
        line("Resets 3:50 PM", 190, 470),
        line("Weekly usage limit", 230, 600),
        line("88% remaining", 780, 600),
        line("Resets Dec 3, 2026 9:00 AM", 270, 670),
    )

    // Another app's usage page listing Claude models: model names don't say whose page it is.
    val resellerUsage = listOf(
        line("Premium requests", 220, 300),
        line("40% used", 800, 300),
        line("Resets Dec 1 at 12:00 AM", 260, 380),
        line("Models", 150, 500),
        line("Claude Sonnet 4.5", 220, 560),
        line("Claude Opus 4.5", 220, 620),
    )

    // A Claude chat where the user quotes their limits: a sentence, not a usage row.
    val claudeChat = listOf(
        line("Claude", 300, 120),
        line("Opus 4.5", 300, 170),
        line("My Max plan shows Current session 84% used,", 500, 600),
        line("resets in 58 min. Should I switch?", 480, 650),
        line("Reply to Claude...", 300, 1900),
    )
}

class UsageScreenParserTest {

    private val now = Instant.parse("2026-07-13T18:00:00Z") // a Monday
    private val zone = ZoneId.of("UTC")

    /** One "Weekly limit" row whose reset line reads [reset], parsed as if captured [at]. */
    private fun weeklyRow(reset: String, at: Instant = now) = UsageScreenParser.parse(
        listOf(line("Weekly limit", 190, 320), line("40% used", 800, 320), line(reset, 260, 400)),
        at,
        zone,
    ).single()

    @Test
    fun detectsThreeWindows() {
        assertEquals(3, UsageScreenParser.parse(Screens.claude, now, zone).size)
    }

    @Test
    fun currentSessionParsedAsUsedWithRelativeReset() {
        val w = UsageScreenParser.parse(Screens.claude, now, zone)[0]
        assertEquals("Current session", w.label)
        assertEquals(WindowKind.SESSION, w.kind)
        assertEquals(84, w.usedPercent)
        assertEquals(16, w.remainingPercent)      // "% used" → remaining is the complement
        assertNotNull(w.resetAt)                  // "in 58 min" resolves to a time
    }

    @Test
    fun allModelsParsedWithWeekdayReset() {
        val w = UsageScreenParser.parse(Screens.claude, now, zone)[1]
        assertEquals("All models", w.label)
        assertEquals(WindowKind.WEEKLY, w.kind)
        assertEquals(24, w.usedPercent)
        assertEquals(76, w.remainingPercent)
        assertNotNull(w.resetAt)                  // "Tue 10:59 AM" resolves to next Tuesday
    }

    @Test
    fun fableOnlyIsZeroUsedWithNoReset() {
        val w = UsageScreenParser.parse(Screens.claude, now, zone)[2]
        assertEquals("Fable only", w.label)
        assertEquals(0, w.usedPercent)
        assertEquals(100, w.remainingPercent)     // 0% used → fully available
        assertNull(w.resetAt)                     // "You haven't used ... yet" has no time
    }

    @Test
    fun parsesGeminiUsageScreen() {
        val windows = UsageScreenParser.parse(Screens.gemini, now, zone)
        assertEquals(2, windows.size)

        val current = windows.first { it.label.contains("current", ignoreCase = true) }
        assertEquals(WindowKind.SESSION, current.kind)
        assertEquals(11, current.usedPercent)
        assertEquals(89, current.remainingPercent)
        assertNotNull(current.resetAt) // "at 11:24 PM" today

        val weekly = windows.first { it.label.contains("weekly", ignoreCase = true) }
        assertEquals(WindowKind.WEEKLY, weekly.kind)
        assertEquals(9, weekly.usedPercent)
        assertEquals(91, weekly.remainingPercent)
        assertEquals(Instant.parse("2026-07-26T17:24:00Z"), weekly.resetAt) // "July 26 at 5:24 PM"
        assertTrue(weekly.resetTimeShown)
    }

    @Test
    fun ignoresStrayPercentageWithNoRealLabel() {
        // Browser chrome noise: a ":D" tab icon misread as "D)" and a stray "2%" nearby.
        val noisy = listOf(
            line("D)", 800, 235),
            line("2%", 860, 235),
        ) + Screens.chatgptWithWeeklyReset
        val windows = UsageScreenParser.parse(noisy, now, zone)
        // No phantom "D)" window — still just the weekly limit + 2 reset checkpoints.
        assertEquals(3, windows.size)
        assert(windows.none { it.label.contains("D)") }) { "labels: ${windows.map { it.label }}" }
        assert(windows[0].label.startsWith("Weekly usage limit"))
    }

    @Test
    fun chatgptWeeklyLimitGetsItsOwnMonthNameReset() {
        val windows = UsageScreenParser.parse(Screens.chatgptWithWeeklyReset, now, zone)
        assertEquals(3, windows.size)

        val weekly = windows[0]
        assert(weekly.label.startsWith("Weekly usage limit")) { "label was: ${weekly.label}" }
        assertEquals(99, weekly.remainingPercent)
        // "Jul 21, 2026 3:50 PM" resolves precisely.
        assertEquals(Instant.parse("2026-07-21T15:50:00Z"), weekly.resetAt)

        // The two "Full reset" checkpoints stay separate, no capacity, after the weekly reset.
        val resets = windows.drop(1)
        assertEquals(2, resets.size)
        resets.forEach { assertNull(it.remainingPercent); assertNotNull(it.resetAt) }
        assert(weekly.resetAt!!.isBefore(resets[0].resetAt!!))
    }

    // --- Pasted text (copied from Claude's settings page) ---

    private val pasted = """
        Plan usage limits
        Max (20x)
        Current session
        Starts when a message is sent
        0% used
        Weekly limits
        Learn more about usage limits
        All models
        Resets Thu 4:59 PM
        51% used
        Fable
        Resets Thu 4:59 PM
        92% used
    """.trimIndent()

    @Test
    fun chatgptCombinedLineStillCapturesWeeklyLimit() {
        val windows = UsageScreenParser.parse(Screens.chatgptCombined, now, zone)
        // Weekly limit + two reset checkpoints, kept separate.
        assertEquals(3, windows.size)
        assert(windows[0].label.startsWith("Weekly usage limit")) { "label was: ${windows[0].label}" }
        assertEquals(100, windows[0].remainingPercent)
        windows.drop(1).forEach {
            assertNull(it.remainingPercent)          // reset checkpoints carry no percentage
            assertNotNull(it.resetAt)
        }
    }

    @Test
    fun chatgptSeparatesWeeklyLimitFromResetCheckpoints() {
        val windows = UsageScreenParser.parse(Screens.chatgpt, now, zone)
        // 1 weekly limit (capacity) + 2 reset checkpoints (dates) — NOT folded together.
        assertEquals(3, windows.size)

        val weekly = windows[0]
        assert(weekly.label.startsWith("Weekly usage limit")) { "label was: ${weekly.label}" }
        assertEquals(0, weekly.usedPercent)          // "100% remaining" → 0% used
        assertEquals(100, weekly.remainingPercent)

        val resets = windows.drop(1)
        assertEquals(2, resets.size)
        resets.forEach {
            assertNull(it.remainingPercent)          // a reset is a date, not a capacity
            assertNotNull(it.resetAt)
            assert(it.label.contains("reset", ignoreCase = true)) { "label was: ${it.label}" }
        }
        assert(resets[0].resetAt!!.isBefore(resets[1].resetAt!!)) // 8/11 before 8/12
    }

    @Test
    fun parsesPastedTextIntoThreeWindows() {
        val windows = UsageScreenParser.parseText(pasted, now, zone)
        assertEquals(3, windows.size)

        assertEquals("Current session", windows[0].label)
        assertEquals(WindowKind.SESSION, windows[0].kind)
        assertEquals(0, windows[0].usedPercent)
        assertEquals(100, windows[0].remainingPercent)
        assertNull(windows[0].resetAt)               // "Starts when a message is sent" — no time

        assertEquals("All models", windows[1].label)
        assertEquals(51, windows[1].usedPercent)
        assertEquals(49, windows[1].remainingPercent)
        assertNotNull(windows[1].resetAt)            // "Thu 4:59 PM"

        assertEquals("Fable", windows[2].label)
        assertEquals(92, windows[2].usedPercent)
        assertEquals(8, windows[2].remainingPercent)
        assertNotNull(windows[2].resetAt)
    }

    // --- Formats the Screenshot Inbox meets on Gemini, Perplexity and Muse ---

    @Test
    fun dayFirstDatesWithTime() {
        val expected = Instant.parse("2026-08-27T10:18:00Z")
        assertEquals(expected, weeklyRow("Resets on 27 Aug at 10:18").resetAt)
        assertEquals(expected, weeklyRow("Resets 27 Aug at 10:18").resetAt)
    }

    @Test
    fun fullWeekdayNameWithAt() {
        // Monday 18:00 → the coming Thursday.
        assertEquals(Instant.parse("2026-07-16T15:00:00Z"), weeklyRow("Resets Thursday at 3:00 PM").resetAt)
    }

    @Test
    fun twentyFourHourTimeIsTheNextOneAfterCapture() {
        assertEquals(Instant.parse("2026-07-13T19:18:00Z"), weeklyRow("Resets at 19:18").resetAt)
        assertEquals(Instant.parse("2026-07-14T17:18:00Z"), weeklyRow("Resets at 17:18").resetAt)
    }

    @Test
    fun tomorrowIsTheNextDayEvenWhenTheTimeIsStillAheadToday() {
        assertEquals(Instant.parse("2026-07-14T21:00:00Z"), weeklyRow("Resets tomorrow at 9:00 PM").resetAt)
    }

    @Test
    fun monthlyIsNotReadAsMonday() {
        // Captured on a Monday evening: reading "monthly" as Monday would give next Monday.
        assertEquals(Instant.parse("2026-07-14T10:00:00Z"), weeklyRow("Resets monthly at 10:00 AM").resetAt)
    }

    @Test
    fun dateWithoutTimeIsLocalMidnightAndSaysSo() {
        val la = ZoneId.of("America/Los_Angeles")
        val w = UsageScreenParser.parse(Screens.muse, Instant.parse("2026-10-27T19:00:00Z"), la).single()
        assertEquals("Weekly limit", w.label)
        assertEquals(37, w.usedPercent)
        assertEquals(Instant.parse("2026-10-31T07:00:00Z"), w.resetAt) // midnight, Pacific daylight time
        assertFalse(w.resetTimeShown)
    }

    @Test
    fun percentLeftIsTakenAsRemaining() {
        val w = UsageScreenParser.parse(Screens.perplexity, now, zone).single()
        assertEquals("Weekly limit", w.label)
        assertEquals(63, w.remainingPercent)
        assertEquals(37, w.usedPercent)
        assertTrue(w.saysUsedOrLeft)
        assertEquals(Instant.parse("2026-07-16T15:00:00Z"), w.resetAt)
    }

    @Test
    fun bareNumberIsMarkedAsNotSayingUsedOrLeft() {
        val w = UsageScreenParser.parse(listOf(line("Weekly limit", 190, 320), line("40%", 800, 320)), now, zone).single()
        assertEquals(40, w.usedPercent) // still assumed "used", but flagged
        assertFalse(w.saysUsedOrLeft)
        assertTrue(UsageScreenParser.parse(Screens.claude, now, zone).all { it.saysUsedOrLeft })
    }

    @Test
    fun updatedLinesAreNeverLabelsOrResets() {
        val orphan = listOf(line("Updated 3 min ago", 190, 280), line("40% used", 800, 320))
        assertTrue(UsageScreenParser.parse(orphan, now, zone).isEmpty())

        val below = listOf(line("Current usage", 200, 320), line("11% used", 780, 320), line("Updated just now", 190, 400))
        assertNull(UsageScreenParser.parse(below, now, zone).single().resetText)

        assertTrue(UsageScreenParser.parseText("Updated just now\n11% used", now, zone).isEmpty())
    }

    @Test
    fun relativeResetCountsFromTheNowArgument() {
        val capturedAt = Instant.parse("2026-07-10T08:00:00Z")
        val session = UsageScreenParser.parse(Screens.claude, capturedAt, zone)[0]
        assertEquals(capturedAt.plus(Duration.ofMinutes(58)), session.resetAt)
    }

    @Test
    fun staleDateStaysInThePastInsteadOfJumpingAYear() {
        val tenMinutesLater = Instant.parse("2026-07-21T16:00:00Z")
        assertEquals(Instant.parse("2026-07-21T15:50:00Z"), weeklyRow("Resets Jul 21 3:50 PM", tenMinutesLater).resetAt)
    }

    @Test
    fun dateEarlyNextYearRollsOver() {
        val newYearsEve = Instant.parse("2026-12-30T12:00:00Z")
        assertEquals(Instant.parse("2027-01-02T09:00:00Z"), weeklyRow("Resets Jan 2 at 9:00 AM", newYearsEve).resetAt)
    }

    @Test
    fun lateDecemberDateSeenInJanuaryIsLastYear() {
        val newYear = Instant.parse("2027-01-02T12:00:00Z")
        assertEquals(Instant.parse("2026-12-30T09:00:00Z"), weeklyRow("Resets Dec 30 at 9:00 AM", newYear).resetAt)
    }

    @Test
    fun unreadableTimeGivesNoResetRatherThanMidnight() {
        val w = weeklyRow("Resets Jul 26 at 5:2A PM")
        assertNull(w.resetAt)
        assertEquals("Resets Jul 26 at 5:2A PM", w.resetText)
    }

    @Test
    fun dottedAmPmKeepsItsHalfOfTheDay() {
        // en-CA and en-IE write "p.m."; dropping it would put the reset 12 hours early.
        assertEquals(Instant.parse("2026-07-13T23:24:00Z"), weeklyRow("Resets at 11:24 p.m.").resetAt)
        assertEquals(Instant.parse("2026-07-14T00:05:00Z"), weeklyRow("Resets at 12:05 a.m.").resetAt)
    }

    @Test
    fun hourOnlyTimesAreReadNotDroppedToMidnight() {
        val at = Instant.parse("2026-11-30T17:00:00Z")
        val threePm = weeklyRow("Resets Dec 4, 3pm", at)
        assertEquals(Instant.parse("2026-12-04T15:00:00Z"), threePm.resetAt)
        assertTrue(threePm.resetTimeShown)
        assertEquals(Instant.parse("2026-12-04T12:00:00Z"), weeklyRow("Resets Dec 4 12pm", at).resetAt)
        assertEquals(Instant.parse("2026-07-16T15:00:00Z"), weeklyRow("Resets Thu 3 p.m.").resetAt)
    }

    @Test
    fun timesDemeterCannotPlaceGiveNoReset() {
        val at = Instant.parse("2026-11-30T17:00:00Z")
        assertNull(weeklyRow("Resets Dec 4, noon", at).resetAt)
        assertNull(weeklyRow("Resets Dec 4, 13pm", at).resetAt)
    }

    @Test
    fun anHourSpanInTheLabelIsASession() {
        val windows = UsageScreenParser.parse(Screens.codex, Instant.parse("2026-11-30T14:00:00Z"), zone)
        assertEquals(listOf("5 hour usage limit", "Weekly usage limit"), windows.map { it.label })
        assertEquals(listOf(WindowKind.SESSION, WindowKind.WEEKLY), windows.map { it.kind })

        listOf("5h limit", "5-hour limit", "3 hrs window").forEach { label ->
            val w = UsageScreenParser.parse(listOf(line(label, 190, 320), line("40% used", 800, 320)), now, zone).single()
            assertEquals(label, WindowKind.SESSION, w.kind)
        }
        // Digits inside model names are not hour spans.
        listOf("o3 high", "GPT-4o", "Claude 3.5 Sonnet").forEach { label ->
            val w = UsageScreenParser.parse(listOf(line(label, 190, 320), line("40% used", 800, 320)), now, zone).single()
            assertEquals(label, WindowKind.WEEKLY, w.kind)
        }
    }

    @Test
    fun aResetGivenOnlyInDaysIsThatDaysMidnightWithNoTime() {
        // "in 2 days" names a day, not a moment: stored like a bare date, as that day's local
        // midnight, never as "now + 48h", whose clock time the screen never gave.
        val days = weeklyRow("Resets in 2 days")
        assertEquals(Instant.parse("2026-07-15T00:00:00Z"), days.resetAt)
        assertFalse(days.resetTimeShown)

        val la = ZoneId.of("America/Los_Angeles")
        val afternoon = Instant.parse("2026-10-27T22:00:00Z") // Tue Oct 27, 3:00 PM PDT
        val w = UsageScreenParser.parse(
            listOf(line("Weekly limit", 190, 320), line("40% used", 800, 320), line("Resets in 2 days", 260, 400)),
            afternoon,
            la,
        ).single()
        assertEquals(Instant.parse("2026-10-29T07:00:00Z"), w.resetAt) // Thu Oct 29, 00:00 PDT
        assertFalse(w.resetTimeShown)
    }

    @Test
    fun aResetGivenWithHoursKeepsItsExactTime() {
        val withHours = weeklyRow("Resets in 1 day 3 hours")
        assertEquals(now.plus(Duration.ofHours(27)), withHours.resetAt)
        assertTrue(withHours.resetTimeShown)
        // "0h" still states the hour: this is an exact 48 hours, not a whole-days reading.
        val zeroHours = weeklyRow("Resets in 2d 0h")
        assertEquals(now.plus(Duration.ofDays(2)), zeroHours.resetAt)
        assertTrue(zeroHours.resetTimeShown)
    }
}
