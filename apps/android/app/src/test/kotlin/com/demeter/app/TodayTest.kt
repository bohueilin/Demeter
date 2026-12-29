package com.demeter.app

import com.demeter.app.ui.screens.leadLine
import com.demeter.app.ui.screens.leadWindow
import com.demeter.app.ui.screens.nextTitle
import com.demeter.app.ui.screens.nextToUse
import com.demeter.app.ui.screens.nothingToRush
import com.demeter.app.ui.screens.quickLeads
import com.demeter.domain.model.CadenceBasis
import com.demeter.domain.model.CapacityState
import com.demeter.domain.model.ConfirmationState
import com.demeter.domain.model.MonitoredAccount
import com.demeter.domain.model.Projection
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
    fun `an old number asks for a look before the tool is recommended`() {
        val weekly = limit(claude, 80, Duration.ofDays(1))
        assertEquals("Use Claude next", nextTitle("Claude", weekly.copy(observedAt = now.minus(Duration.ofHours(6))), now))
        assertEquals("Check Claude first", nextTitle("Claude", weekly.copy(observedAt = now.minus(Duration.ofHours(7))), now))
    }

    @Test
    fun `the Mac's numbers stay current between its readings`() {
        fun title(hours: Long, kind: WindowKind) = nextTitle(
            "Gemini",
            limit(gemini, 80, Duration.ofDays(1), kind).copy(observedAt = now.minus(Duration.ofHours(hours)), source = SourceType.BRIDGE),
            now,
        )
        assertEquals("Use Gemini next", title(9, WindowKind.WEEKLY))
        assertEquals("Check Gemini first", title(10, WindowKind.WEEKLY))
        assertEquals("Check Gemini first", title(2, WindowKind.SESSION))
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
            "Nothing to suggest" to "Claude is back first: in 2h.",
            calm(
                limit(claude, 60, Duration.ofDays(3)), limit(claude, 0, Duration.ofHours(2), WindowKind.SESSION),
                limit(gemini, 0, Duration.ofDays(1)),
            ),
        )
        assertEquals(
            "Nothing to rush" to "Next reset: Gemini, Sun, in 5 days.",
            calm(limit(claude, 4, Duration.ofDays(6)), limit(gemini, 3, Duration.ofDays(5))),
        )
        assertEquals(
            "Add a reset time" to "Then Demeter can tell you which tool to use next.",
            calm(limit(claude, 50, resetsIn = null)),
        )
        // Only Perplexity: it is never suggested, however much would be lost.
        val alone = mapOf(perplexity.id to listOf(limit(perplexity, 91, Duration.ofHours(18))))
        assertEquals("Next reset: Perplexity" to "It resets in 18h.", nothingToRush(listOf(perplexity), alone, now, utc))
        assertEquals("Then Demeter can show what's left and when it resets.", nothingToRush(listOf(perplexity), emptyMap(), now, utc).second)
    }

    @Test
    fun `not everything is used up while a tool has no current number`() {
        val tryGemini = "Try Gemini" to "Every tool with a number is used up. Add Gemini's number to see what's left."
        val claudeUsedUp = limit(claude, 0, Duration.ofDays(3))
        assertEquals(tryGemini, calm(claudeUsedUp))
        assertEquals(tryGemini, calm(claudeUsedUp, limit(gemini, 40, Duration.ofHours(-1))))
    }

    @Test
    fun `not everything is used up while Perplexity has something left`() {
        val claudeUsedUp = limit(claude, 0, Duration.ofDays(3))
        val geminiUsedUp = limit(gemini, 0, Duration.ofDays(4))
        val perplexityLeft = limit(perplexity, 95, Duration.ofDays(9), WindowKind.MONTHLY)
        val nothing = "Nothing to suggest" to "Claude is back first: Fri, in 3 days."
        assertEquals(nothing, calm(claudeUsedUp, geminiUsedUp, perplexityLeft))
        assertEquals(
            "Try Gemini" to "There is nothing else to suggest. Add Gemini's number to see what's left.",
            calm(claudeUsedUp, perplexityLeft),
        )
        assertEquals(
            "Nothing to suggest" to "Demeter doesn't know yet when the next tool comes back.",
            calm(claudeUsedUp.copy(resetAt = null), geminiUsedUp.copy(resetAt = null), perplexityLeft),
        )
        // Used up, or reset since: nothing is left there either.
        val everything = "Everything is used up" to "Claude is back first: Fri, in 3 days."
        assertEquals(everything, calm(claudeUsedUp, geminiUsedUp, limit(perplexity, 0, Duration.ofDays(9), WindowKind.MONTHLY)))
        assertEquals(everything, calm(claudeUsedUp, geminiUsedUp, limit(perplexity, 95, Duration.ofDays(-1), WindowKind.MONTHLY)))
        // Waiting for its short limit it still shows 95% left, so "used up" would be untrue.
        assertEquals(
            nothing,
            calm(claudeUsedUp, geminiUsedUp, perplexityLeft, limit(perplexity, 0, Duration.ofHours(2), WindowKind.SESSION)),
        )
    }

    @Test
    fun `a tool waiting for its five-hour limit is never the one to try`() {
        // Its weekly limit has reset and was rolled forward, so only the 5-hour one is known.
        val rolledForward = limit(claude, 0, Duration.ofDays(6)).copy(
            capacity = CapacityState.UnknownLimit(), projection = Projection(now.minusSeconds(1200), 1, CadenceBasis.VENDOR_DOCUMENTED),
        )
        val session = limit(claude, 0, Duration.ofHours(2), WindowKind.SESSION)
        assertEquals(
            "Everything is used up" to "Claude is back first: in 2h.",
            calm(rolledForward, session, limit(gemini, 0, Duration.ofDays(3))),
        )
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
    fun `the main limit leads, however new another one is`() {
        val side = limit(claude, 90, Duration.ofDays(3)).copy(id = "side")
        for ((main, other) in listOf("Weekly limit" to "Fable only", "Codex weekly" to "Codex weekly (codex_other)")) {
            val own = side.copy(id = "main", label = main, observedAt = now.minus(Duration.ofDays(1)))
            assertEquals("main", leadWindow(listOf(side.copy(label = other), own), now, utc)?.id)
        }
    }

    @Test
    fun `between two limits of one kind the newest number leads`() {
        val old = limit(claude, 80, Duration.ofDays(3)).copy(id = "old", observedAt = now.minus(Duration.ofDays(1)))
        val new = limit(claude, 12, Duration.ofDays(3)).copy(id = "new", label = "Weekly usage limit")
        assertEquals("new", leadWindow(listOf(old, new), now, utc)?.id)
    }

    @Test
    fun `reminder times fit the length of the limit`() {
        val day = 24 * 60
        assertEquals(listOf(3 * day, 2 * day, day, 0), quickLeads(limit(claude, 50, Duration.ofDays(3))))
        assertEquals(listOf(120, 60, 0), quickLeads(limit(claude, 50, Duration.ofHours(3), WindowKind.SESSION)))
    }
}
