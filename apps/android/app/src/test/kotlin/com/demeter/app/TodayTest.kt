package com.demeter.app

import com.demeter.app.ui.screens.leadLine
import com.demeter.app.ui.screens.leadWindow
import com.demeter.app.ui.screens.nextToUse
import com.demeter.app.ui.screens.nothingToRush
import com.demeter.app.ui.screens.quickLeads
import com.demeter.domain.model.CapacityState
import com.demeter.domain.model.ConfirmationState
import com.demeter.domain.model.MonitoredAccount
import com.demeter.domain.model.Provider
import com.demeter.domain.model.SourceType
import com.demeter.domain.model.UsageWindow
import com.demeter.domain.model.WindowKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

/** What Today's top card says: the tool to use next, or why none stands out. */
class TodayTest {

    private val now = Instant.parse("2026-12-01T12:00:00Z") // a Tuesday
    private val utc = ZoneOffset.UTC

    private val claude = tool("Claude", Provider.ANTHROPIC)
    private val gemini = tool("Gemini", Provider.GOOGLE)
    private val perplexity = tool("Perplexity", Provider.PERPLEXITY)

    private fun tool(name: String, provider: Provider) = MonitoredAccount(name, provider, name, Instant.EPOCH)

    private fun limit(tool: MonitoredAccount, left: Int, resetsIn: Duration?, kind: WindowKind = WindowKind.WEEKLY) = UsageWindow(
        id = "${tool.id}-$kind", accountId = tool.id, label = "${kind.displayLabel} limit", kind = kind,
        capacity = if (left == 0) CapacityState.Exhausted else CapacityState.Known(left),
        resetAt = resetsIn?.let(now::plus), windowDuration = null, observedAt = now.minusSeconds(600),
        source = SourceType.SCREENSHOT, confirmation = ConfirmationState.UNREVIEWED,
    )

    private fun next(vararg limits: UsageWindow) =
        nextToUse(listOf(claude, gemini, perplexity), limits.groupBy { it.accountId }, now, utc)?.nickname

    private fun calm(vararg limits: UsageWindow) =
        nothingToRush(listOf(claude, gemini, perplexity), limits.groupBy { it.accountId }, now, utc)

    @Test
    fun `a tool whose five-hour limit is used up is not the one to use now`() {
        val weekly = limit(claude, 80, Duration.ofDays(1))
        val other = limit(gemini, 40, Duration.ofDays(3))
        assertEquals("Claude", next(weekly, other))
        assertEquals("Gemini", next(weekly, limit(claude, 0, Duration.ofHours(2), WindowKind.SESSION), other))
        // Once that limit has reset, the tool is free again.
        assertEquals("Claude", next(weekly, limit(claude, 0, Duration.ofHours(-1), WindowKind.SESSION), other))
    }

    @Test
    fun `Perplexity is never the one to use next`() {
        assertNull(next(limit(perplexity, 95, Duration.ofHours(5))))
    }

    @Test
    fun `with nothing to use up the card says why`() {
        assertEquals("Add your numbers" to "Then Demeter can tell you which tool to use next.", calm())
        assertEquals(
            "Everything is used up" to "Gemini is back first: tomorrow, 12:00 PM.",
            calm(limit(claude, 0, Duration.ofDays(3)), limit(gemini, 0, Duration.ofDays(1))),
        )
        // A used-up 5-hour limit blocks Claude sooner than its weekly limit resets.
        assertEquals(
            "Everything is used up" to "Claude is back first: in 2h.",
            calm(
                limit(claude, 60, Duration.ofDays(3)), limit(claude, 0, Duration.ofHours(2), WindowKind.SESSION),
                limit(gemini, 0, Duration.ofDays(1)),
            ),
        )
        assertEquals(
            "Nothing to rush" to "Next reset: Gemini, Sun, in 5 days.",
            calm(limit(claude, 4, Duration.ofDays(6)), limit(gemini, 3, Duration.ofDays(5))),
        )
        assertEquals("Nothing to rush" to "No reset is coming up.", calm(limit(claude, 50, resetsIn = null)))
    }

    @Test
    fun `not everything is used up while a tool has no current number`() {
        val tryGemini = "Try Gemini" to "Every tool with a number is used up. Add Gemini's number to see what's left."
        val claudeUsedUp = limit(claude, 0, Duration.ofDays(3))
        assertEquals(tryGemini, calm(claudeUsedUp))
        assertEquals(tryGemini, calm(claudeUsedUp, limit(gemini, 40, Duration.ofHours(-1))))
    }

    @Test
    fun `a limit that stands in for the main one is named`() {
        val weekly = limit(gemini, 40, Duration.ofDays(2))
        val hasReset = limit(gemini, 40, Duration.ofDays(-2))
        val session = limit(gemini, 70, Duration.ofHours(3), WindowKind.SESSION)
        assertEquals("Resets Thu, in 2 days", leadLine(weekly, listOf(weekly, session), now, utc))
        assertEquals("5-hour limit · Resets in 3h", leadLine(session, listOf(hasReset, session), now, utc))
        // The Mac helper's side quota is never the Gemini app's own number.
        val antigravity = weekly.copy(id = "a", label = "Antigravity weekly")
        assertEquals("Antigravity weekly · Resets Thu, in 2 days", leadLine(antigravity, listOf(antigravity), now, utc))
    }

    @Test
    fun `a one-time checkpoint never hides that the main limit needs a number`() {
        val hasReset = limit(gemini, 40, Duration.ofDays(-2))
        val once = limit(gemini, 100, Duration.ofDays(9), WindowKind.CUSTOM)
        assertEquals(hasReset, leadWindow(listOf(hasReset, once), now, utc))
        assertEquals(once, leadWindow(listOf(once), now, utc))
    }

    @Test
    fun `reminder times fit the length of the limit`() {
        val day = 24 * 60
        assertEquals(listOf(3 * day, 2 * day, day, 0), quickLeads(limit(claude, 50, Duration.ofDays(3))))
        assertEquals(listOf(120, 60, 0), quickLeads(limit(claude, 50, Duration.ofHours(3), WindowKind.SESSION)))
    }
}
