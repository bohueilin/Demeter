package com.demeter.app

import com.demeter.app.data.ScreenImporter
import com.demeter.app.platform.OcrLine
import com.demeter.domain.model.Provider
import com.demeter.domain.model.WindowKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * The Claude Android app's Usage screen as it looked on the owner's Pixel on 2026-12-01, right
 * after the weekly reset: a weekly "All models" row plus "Limit resets" and "Credits" sections
 * that are not usage windows. Positions come from that screen's layout.
 */
class ClaudeAppUsageScreenTest {

    private fun line(text: String, cx: Int, cy: Int): OcrLine {
        val half = maxOf(60, text.length * 22) / 2
        return OcrLine(text, maxOf(0, cx - half), cy - 22, minOf(1080, cx + half), cy + 22)
    }

    private val screen = listOf(
        line("10:01", 132, 80),
        line("Usage", 540, 238),
        line("Weekly limits", 171, 382),
        line("All models", 426, 487),
        line("0% used", 869, 489),
        line("Resets Tue 9:59 AM", 201, 599),
        line("Limit resets", 159, 727),
        line("Fable reset · 2", 191, 827),
        line("Reset for free", 864, 856),
        line("First expires Mar 8", 214, 902),
        line("Weekly reset · 2", 211, 1002),
        line("Reset for free", 864, 1031),
        line("First expires Dec 10", 222, 1063),
        line("Each button uses the reset that expires first.", 385, 1151),
        line("Credits", 122, 1239),
        line("Usage credits", 190, 1324),
        line("Turn on usage credits to keep using Claude if you hit a plan limit. Learn more.", 470, 1411),
        line("Monthly spend limit", 450, 1557),
        line("20 credits", 927, 1559),
        line("Current balance", 214, 1701),
        line("0 credits", 706, 1703),
    )

    @Test
    fun `the Claude app's usage screen applies on its own with only the weekly row`() {
        val zone = ZoneId.of("America/Los_Angeles")
        val captured = ZonedDateTime.of(2026, 12, 1, 10, 1, 33, 0, zone).toInstant()
        val candidate = ScreenImporter.analyze(screen, captured, zone)!!
        assertEquals(Provider.ANTHROPIC, candidate.provider)
        assertNull(candidate.needsReviewBecause)
        val w = candidate.windows.single()
        assertEquals("All models", w.label)
        assertEquals(WindowKind.WEEKLY, w.kind)
        assertEquals(100, w.remainingPercent)
        // "Tue 9:59 AM" seen two minutes after this week's reset means next Tuesday.
        assertEquals(Instant.parse("2026-12-08T17:59:00Z"), w.resetAt)
    }
}
