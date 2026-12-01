package com.demeter.app

import com.demeter.app.bridge.BridgeWindow
import com.demeter.app.bridge.CollectorHealth
import com.demeter.app.platform.capture.BridgeInbox
import com.demeter.domain.model.Provider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant

/** Which snapshot windows are left out, and what the pairing's collector line says. */
class BridgeSnapshotRulesTest {

    private val now = Instant.parse("2026-12-01T12:00:00Z")

    private fun window(observedAt: Instant, resetsAt: Instant?, collector: String = "claude", limitId: String = "session") =
        BridgeWindow(
            Provider.ANTHROPIC, collector, limitId, 300, 80.0, resetsAt, observedAt,
            plan = null, feed = "claude-usage-report", feedBasis = "documented",
        )

    // ---- a finished cycle's figure never stands as current ----

    @Test
    fun aReadingWhoseResetHadPassedWhenTheMacReadItIsLeftOut() {
        // Claude's report (or a Codex session log) still carried last cycle's 80%, reset 13:00, read at 13:30.
        val stale = window(observedAt = now.minus(Duration.ofMinutes(30)), resetsAt = now.minus(Duration.ofHours(1)))
        assertTrue(BridgeInbox.skipped(stale, emptySet(), now))
        // A reset at the very moment of the read already began the next cycle.
        val atRead = window(observedAt = now.minus(Duration.ofMinutes(30)), resetsAt = now.minus(Duration.ofMinutes(30)))
        assertTrue(BridgeInbox.skipped(atRead, emptySet(), now))
    }

    @Test
    fun aReadingTrueWhenReadIsKeptDatedWhenItWasTrue() {
        // Read at 11:00 before its 11:30 reset: true then, and the card shows it has reset since.
        val endedSince = window(observedAt = now.minus(Duration.ofHours(1)), resetsAt = now.minus(Duration.ofMinutes(30)))
        assertFalse(BridgeInbox.skipped(endedSince, emptySet(), now))
        assertFalse(BridgeInbox.skipped(window(now, now.plus(Duration.ofHours(3))), emptySet(), now))
        // No reset given: nothing to compare.
        assertFalse(BridgeInbox.skipped(window(now, null), emptySet(), now))
    }

    @Test
    fun aMacClockRunningAheadDoesNotMakeAFreshReadingLookStale() {
        // The Mac's clock is 2 hours fast; the vendor's reset is 1 hour from now.
        val ahead = window(observedAt = now.plus(Duration.ofHours(2)), resetsAt = now.plus(Duration.ofHours(1)))
        assertFalse(BridgeInbox.skipped(ahead, emptySet(), now))
    }

    // ---- "Don't track this" ----

    @Test
    fun anIgnoredWindowIsLeftOutAndOnlyThatOne() {
        val fable = window(now, now.plus(Duration.ofDays(3)), limitId = "fable")
        val allModels = window(now, now.plus(Duration.ofDays(3)), limitId = "weekly")
        val ignored = setOf(fable.windowKey)
        assertTrue(BridgeInbox.skipped(fable, ignored, now))
        assertFalse(BridgeInbox.skipped(allModels, ignored, now))
    }

    @Test
    fun anIgnoredKeyReadsBackAsTheLabelItWasAskedAs() {
        val codexOther = BridgeWindow(
            Provider.OPENAI, "codex-rollout", "codex_other", 10080, 10.0, null, now,
            plan = null, feed = "codex-rollout", feedBasis = "observed",
        )
        assertEquals("Codex weekly (codex_other)", BridgeInbox.questionFor(codexOther.windowKey, "")?.label)
        assertNull(BridgeInbox.questionFor("not a key", ""))
    }

    // ---- the collector line ----

    @Test
    fun aFallbackReadSaysWhyRatherThanABareOkBesideTheError() {
        val line = BridgeInbox.collectorStatus(
            listOf(
                CollectorHealth("codex", "error", "Codex app-server exited before answering."),
                CollectorHealth("codex-rollout", "ok", "Read from Codex's newest session log because the app-server could not be read."),
            ),
        )!!
        assertFalse(line, line.contains("Codex OK"))
        assertTrue(line, line.endsWith("Codex: Read from Codex's newest session log because the app-server could not be read."))
    }

    @Test
    fun noUsageLimitsIsReportedAsSaidAndAPlainOkStaysShort() {
        assertEquals(
            "Codex: Codex reported no usage limits for this login.",
            BridgeInbox.collectorStatus(listOf(CollectorHealth("codex", "unavailable", "Codex reported no usage limits for this login."))),
        )
        assertEquals("Codex OK · Claude OK", BridgeInbox.collectorStatus(listOf(CollectorHealth("codex", "ok", null), CollectorHealth("claude", "ok", null))))
        assertNull(BridgeInbox.collectorStatus(emptyList()))
    }
}
