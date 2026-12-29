package com.demeter.app

import com.demeter.app.data.PasteParser
import com.demeter.app.data.UsageScreenParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.regex.Pattern

class PasteParserTest {

    private val zone = ZoneId.of("America/Los_Angeles")
    private val now = ZonedDateTime.of(2026, 10, 27, 15, 0, 0, 0, zone).toInstant()

    private fun parse(text: String) = PasteParser.parse(text, now, zone)

    @Test
    fun `pasted whole days name a day, the same way a screenshot does`() {
        val r = parse("Weekly limit 40% used, resets in 2 days")
        assertEquals(LocalDate.of(2026, 10, 29).atStartOfDay(zone).toInstant() to false, r.reset)
        assertEquals(40 to false, r.percent to r.isLeft)
    }

    @Test
    fun `hours, minutes or a date with a time make it an exact moment`() {
        assertEquals(now.plus(Duration.ofHours(52)) to true, parse("62% used · resets in 2 days 4 hours").reset)
        assertEquals(now.plus(Duration.ofMinutes(58)) to true, parse("resets in 58 min").reset)
        assertEquals(Instant.parse("2026-10-31T16:00:00Z") to true, parse("88% remaining\nResets Oct 31, 2026 9:00 AM").reset)
    }

    @Test
    fun `a decimal is rounded, not cut to its last digits`() {
        assertEquals(99 to false, parse("99.5% used").let { it.percent to it.isLeft })
        assertEquals(12 to true, parse("12,3% left").let { it.percent to it.isLeft })
    }

    @Test
    fun `digits of other scripts give no number and never crash`() {
        for (text in listOf("٢٤% used", "٢4% used", "2٤% used", "२४.५% left", "Weekly limit\n٢٤% used\nResets in ٣ days", "resets Dec ٣١ at ٣:٠٠ PM", "resets ٨/١١")) {
            val r = parse(text)
            assertNull(text, r.percent)
            assertNull(text, r.reset)
            assertEquals(text, emptyList<Any>(), UsageScreenParser.parseText(text, now, zone))
        }
    }

    @Test
    fun `a percentage found by Android's own rules is always a number`() {
        // Android's \d matches every script's digits; this flag makes the JVM's do the same.
        val asOnAndroid = Pattern.compile(UsageScreenParser.PERCENT_NUMBER, Pattern.UNICODE_CHARACTER_CLASS)
        for (text in listOf("٢٤%", "٢4%", "24.५%")) {
            val m = asOnAndroid.matcher(text)
            while (m.find()) UsageScreenParser.wholePercent(m.group(1)!!)
        }
        assertFalse(asOnAndroid.matcher("٢٤%").find())
        assertFalse(asOnAndroid.matcher("٢4%").find())
    }

    @Test
    fun `nothing is assumed that the text does not say`() {
        val bare = parse("38%")
        assertEquals(38, bare.percent)
        assertNull(bare.isLeft)
        assertNull(bare.reset)
        assertEquals(38 to true, parse("62% used, 38% left").let { it.percent to it.isLeft })
    }
}
