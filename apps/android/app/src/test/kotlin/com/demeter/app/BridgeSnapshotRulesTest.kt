package com.demeter.app

import com.demeter.app.bridge.BridgeWindow
import com.demeter.app.bridge.CollectorHealth
import com.demeter.app.bridge.PairingProposal
import com.demeter.app.data.BridgePairingEntity
import com.demeter.app.platform.capture.BridgeInbox
import com.demeter.domain.model.Provider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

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
    fun aMacClockRunningAheadIsTakenOffTheTimeANumberWasRead() {
        fun at(minutes: Long) = now.plus(Duration.ofMinutes(minutes))
        assertEquals(at(-75), BridgeInbox.readAt(at(45), issuedAt = at(120), now))
        assertEquals(at(-10), BridgeInbox.readAt(at(-10), issuedAt = at(-5), now))
        assertEquals(now, BridgeInbox.readAt(at(30), issuedAt = at(20), now))
    }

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

    // ---- a Mac that has gone quiet ----

    private fun mac(issuedAt: Instant?, pairedAt: Instant = now.minus(Duration.ofDays(30)), keyId: String = "k1") =
        BridgePairingEntity(keyId, "Mac mini", "", keyId, pairedAt.epochSecond, 1, issuedAt?.epochSecond, null, null)

    @Test
    fun aMacIsCalledQuietOnlyAfterADayWithoutANewFile() {
        fun line(vararg macs: BridgePairingEntity) = BridgeInbox.quietLine(macs.toList(), now, ZoneOffset.UTC)
        fun ago(hours: Long) = now.minus(Duration.ofHours(hours))
        assertNull(line())
        assertNull(line(mac(ago(24))))
        assertEquals("No new numbers from your Mac since yesterday.", line(mac(ago(25))))
        // 2026-12-01 is a Tuesday.
        assertEquals("No new numbers from your Mac since Saturday.", line(mac(ago(72))))
        assertEquals("No new numbers from your Mac since Nov 24.", line(mac(ago(7 * 24))))
        // An old Mac left paired says nothing while the new one still sends.
        assertNull(line(mac(ago(500)), mac(ago(1), keyId = "k2")))
        // Paired, but no file since: counted from the pairing.
        assertNull(line(mac(null, pairedAt = ago(2))))
        assertEquals("No new numbers from your Mac since yesterday.", line(mac(null, pairedAt = ago(30))))
    }

    @Test
    fun aKeyAlreadyPairedIsNotOfferedAgain() {
        fun proposal(keyId: String) = PairingProposal("another-id", "Mac mini", "", keyId, now)
        assertFalse(BridgeInbox.isNew(proposal("k1"), listOf(mac(now))))
        assertTrue(BridgeInbox.isNew(proposal("k2"), listOf(mac(now))))
    }
}
