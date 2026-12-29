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
import java.time.ZoneOffset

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

    // Demeter's own pages, as the page lays them out.
    private val demeterToday = listOf(
        line("Demeter", 150, 220),
        line("Use Claude next", 400, 420),
        line("72% left", 250, 600),
        line("Screenshot 27 min ago", 820, 620),
        line("Resets Sat, in 2 days", 300, 770),
        line("That's about 35% a day until then.", 330, 825),
        line("Open Claude", 540, 957),
        line("After that", 130, 1325),
        line("ChatGPT", 320, 1440),
        line("55% left", 815, 1447),
        line("Resets Mon, in 4 days", 390, 1500),
        line("27 min ago", 820, 1505),
        line("Update my numbers", 540, 2247),
    )

    private val demeterTool = listOf(
        line("Claude", 300, 220),
        line("Weekly limit", 380, 455),
        line("72% left", 250, 600),
        line("Resets Sat, in 2 days", 300, 770),
        line("Dec 26, 2026 9:11 AM", 290, 820),
        line("From your Mac 25 min ago. Tap to correct it.", 420, 940),
        line("Other limits", 180, 1260),
        line("5-hour limit", 200, 1365),
        line("64% left", 830, 1390),
        line("Resets in 2h 59m", 220, 1420),
    )

    // Review lists the very numbers Demeter wasn't sure about.
    private val demeterReview = listOf(
        line("Is this right?", 300, 220),
        line("Claude", 340, 400),
        line("This looks like Claude, but Demeter isn't sure.", 500, 520),
        line("Current session", 230, 620),
        line("16% left, resets in 58 min", 300, 665),
        line("All models", 200, 730),
        line("76% left, resets tomorrow, 10:59 AM", 380, 775),
        line("Don't save", 700, 900),
        line("Save", 920, 900),
    )

    private val demeterTypeIn = listOf(
        line("All models", 300, 220),
        line("Copy what Claude's usage page says.", 400, 370),
        line("24 %", 200, 630),
        line("used", 480, 620),
        line("left", 640, 620),
        line("Used up", 190, 760),
        line("It doesn't say", 480, 760),
        line("So 76% left.", 200, 840),
        line("Resets tomorrow, 10:59 AM", 330, 1150),
    )

    // The notification shade, and the page that previews the same words.
    private val demeterReminder = listOf(
        line("Claude: 72% left · resets Sat, in 2 days", 500, 900),
        line("Weekly limit, checked 25 min ago. Use it before it resets.", 520, 950),
    )

    // A reminder with an old number names the limit as its page does.
    private val demeterOldReminder = listOf(
        line("Claude (All models) resets Sat, in 2 days", 500, 900),
        line("You had 72% left 2 days ago. Take a new screenshot", 520, 950),
        line("to see what is left now.", 300, 990),
    )

    // The reminder's own page, its last lines half hidden by a small preview of another picture.
    private val demeterReminderPage = listOf(
        line("Reminders", 200, 260),
        line("When it resets", 550, 500),
        line("Only if at least this much is left", 400, 860),
        line("Any amount", 230, 970),
        line("1%", 440, 970),
        line("50%", 940, 970),
        line("Remind me anyway", 380, 1520),
        line("l models) resets tomorrow, 9:44 AM", 560, 1820),
        line("4% left 8h 2m ago. Take a new screenshot to", 620, 1870),
    )

    // In large text a notification is cut before it says when the number was checked.
    private val demeterReminderCut = listOf(
        line("ChatGPT: 55% left · resets in 23h 59m", 500, 900),
        line("Weekly usage limit, c…", 520, 950),
    )

    private val demeterHistory = listOf(
        line("History", 200, 260),
        line("Updated from your screenshot: Current session 64%", 500, 400),
        line("left · All models 72% left · Fable only 100% left.", 500, 450),
        line("3 min ago", 200, 500),
        line("Reminder sent on time, 1 day before the reset.", 480, 600),
    )

    private val demeterHistoryPasted = listOf(
        line("Updated from text you pasted: Weekly limit 72% left.", 500, 400),
        line("3 min ago", 200, 450),
    )

    private val demeterHistoryUndone = listOf(
        line("Update undone: Weekly limit 72% left.", 500, 400),
        line("3 min ago", 200, 450),
    )

    // Today without a red card, and an iPhone's picture waiting for a look, each cropped to a number.
    private val demeterCalmCards = listOf(
        "Nothing to suggest", "Everything is used up", "Every tool with a number is used up. Add Gemini's",
        "Add a reset time", "Next reset: Perplexity", "Date unknown, added 3 min ago",
    ).map { listOf(line(it, 300, 300), line("Weekly limit", 200, 400), line("60% left", 800, 400), line("Resets Thu, in 2 days", 250, 450)) }

    private val demeterUpdated = listOf(
        line("Claude updated", 300, 900),
        line("Checked just now: Weekly limit 72% left", 500, 950),
    )

    // A home screen with the widget on it.
    private val demeterWidget = listOf(
        line("9:41", 150, 65),
        line("Use Work next", 170, 300),
        line("+2 more", 800, 300),
        line("Work", 200, 350),
        line("42% left", 800, 350),
        line("Resets Tue 11:00 AM", 290, 390),
        line("checked 9:14 AM", 780, 390),
        line("Personal", 220, 450),
        line("Needs a new number", 300, 490),
    )

    // A narrow widget: the title is cut short and the nickname is the app's name.
    private val demeterWidgetTitleCut = listOf(
        line("Use Cla…", 120, 300),
        line("Claude", 200, 350),
        line("42% left", 800, 350),
        line("Resets Tue 11:00 AM", 290, 390),
        line("checked 9:14 AM", 780, 390),
    )

    // The widget's one-line row, age before the figure, with no title in the picture at all.
    private val demeterWidgetCompact = listOf(
        line("ChatGPT", 150, 350),
        line("checked Nov 24 · 42% left", 700, 350),
    )

    // Today cropped to its top card, with Perplexity's row under it.
    private val demeterNothing = listOf(
        line("Nothing to suggest", 300, 300),
        line("Claude is back first: Thu, in 3 days.", 400, 360),
        line("Perplexity", 340, 500),
        line("95% left", 940, 500),
        line("Resets Jan 6, in 9 days", 370, 545),
    )

    private val demeterTryAnother = listOf(
        line("Try Gemini", 300, 300),
        line("There is nothing else to suggest. Add Gemini's", 400, 360),
        line("number to see what's left.", 400, 400),
    ) + demeterNothing.drop(2)

    private val demeterFullReset = listOf(
        line("ChatGPT: 40% left · expires in 23h 59m", 500, 900),
        line("Full reset · Jan 6, che…", 520, 950),
        line("Weekly usage limit", 520, 1000),
    )

    /** Everything of Demeter's that shows usage numbers, whole or cropped. */
    val demeterOwn = listOf(
        demeterToday, demeterToday.subList(1, 7), demeterTool, demeterReview, demeterTypeIn,
        demeterReminder, demeterOldReminder, demeterReminderPage, demeterReminderCut, demeterHistory,
        demeterHistoryPasted, demeterHistoryUndone, demeterUpdated,
        demeterWidget, demeterWidgetTitleCut, demeterWidgetCompact,
        demeterNothing, demeterTryAnother, demeterFullReset,
    ) + demeterCalmCards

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
    fun aCurlyApostropheReadsTheSame() {
        val curly = Screens.claude.map { it.copy(text = it.text.replace('\'', '\u2019')) }
        assertEquals("You haven\u2019t used Fable yet", UsageScreenParser.parse(curly, now, zone)[2].resetText)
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

    @Test
    fun pastedResetBelongsToTheLimitItStandsWith() {
        fun read(text: String) = UsageScreenParser.parseText(text, now, zone).map { Triple(it.label, it.remainingPercent, it.resetAt) }
        val session = Instant.parse("2026-07-13T19:50:00Z")
        val weekly = Instant.parse("2026-07-21T09:00:00Z")
        // ChatGPT and Gemini write the reset under the amount, and an amount may be cut in two.
        assertEquals(
            listOf(Triple("5 hour usage limit", 62, session), Triple("Weekly usage limit", 88, weekly)),
            read(
                """
                5 hour usage limit
                62%
                remaining
                Resets 7:50 PM
                Weekly usage limit
                88% remaining
                Resets Jul 21, 2026 9:00 AM
                Usage limit resets
                Full reset
                Expires 8/11
                """.trimIndent(),
            ),
        )
        // The last limit has no reset of its own: it never borrows another one's.
        assertEquals(
            listOf(Triple("Current usage", 89, session), Triple("Weekly limit", 91, null)),
            read("Current usage\n11% used\nResets at 7:50 PM\nWeekly limit\n9% used"),
        )
        // A bare number could be either, so it is left out.
        assertEquals(emptyList<Any>(), read("Weekly limit\n62%\nResets at 7:50 PM"))
        // Its reset is left out with it, not given to the limit above.
        assertEquals(
            listOf(Triple("Current session", 100, null), Triple("All models", 76, null)),
            read("Current session\n0% used\nAll models\n24% used\nFable only\n62%\nResets Thu 4:59 PM"),
        )
        assertEquals(
            listOf(Triple("5 hour usage limit", 100, null), Triple("Code review", 90, null)),
            read("5 hour usage limit\n100% remaining\nCode review\n90% remaining\nWeekly usage limit 88% remaining\nResets Jul 21, 2026 9:00 AM"),
        )
    }

    @Test
    fun aPercentageWithADecimalIsRoundedNotCutToItsLastDigits() {
        fun left(amount: String) = listOf(
            UsageScreenParser.parse(listOf(line("Weekly limit", 190, 320), line(amount, 800, 320)), now, zone),
            UsageScreenParser.parseText("Weekly limit\n$amount", now, zone),
        ).map { it.single().remainingPercent }.distinct().single()
        assertEquals(1, left("99.5% used"))
        assertEquals(1, left("0.4% left"))
        assertEquals(0, left("100% used"))
        assertEquals(1, left("99.4% used"))
        assertEquals(13, left("12.5% left"))
        assertEquals(88, left("12,3 % used"))
        assertEquals(76, left("24% used"))
    }

    @Test
    fun aCurrentWeekIsAWeeklyLimit() {
        val windows = UsageScreenParser.parseText("Current session\n5% used\nCurrent week (all models)\n48% used", now, zone)
        assertEquals(listOf(WindowKind.SESSION, WindowKind.WEEKLY), windows.map { it.kind })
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

    @Test
    fun aTypedResetIsReadAsThePageShowsIt() {
        val now = Instant.parse("2026-12-24T16:00:00Z") // a Thursday
        fun typed(text: String) = UsageScreenParser.typedReset(text, now, ZoneOffset.UTC)
        fun shown(iso: String) = Instant.parse(iso) to true
        assertEquals(shown("2026-12-26T13:31:00Z"), typed("Dec 26, 2026 1:31 PM"))
        assertEquals(shown("2026-12-31T13:30:00Z"), typed("Dec 31, 1:30 PM"))
        assertEquals(shown("2026-12-24T19:05:00Z"), typed("3 hr 5 min"))
        assertEquals(shown("2026-12-24T19:05:00Z"), typed("Resets in 3 hr 5 min"))
        assertEquals(shown("2026-12-29T10:59:00Z"), typed("Tue 10:59 AM"))
        // The minutes of a 24-hour time are not the day.
        assertEquals(shown("2026-12-31T19:30:00Z"), typed("19:30 Dec 31"))
        assertEquals(shown("2026-12-31T19:30:00Z"), typed("31 Dec 19:30"))
        // Only a day was given, so no time of day is made up.
        assertEquals(Instant.parse("2026-12-31T00:00:00Z") to false, typed("Dec 31"))
        assertNull(typed(""))
        assertNull(typed("soon"))
    }
}
