package com.demeter.domain

import com.demeter.domain.model.CadenceBasis
import com.demeter.domain.model.CapacityState
import com.demeter.domain.model.ConfirmationState
import com.demeter.domain.model.Projection
import com.demeter.domain.model.EvidenceAxis
import com.demeter.domain.model.DashboardPolicy
import com.demeter.domain.model.FreshnessPolicy
import com.demeter.domain.model.SourceType
import com.demeter.domain.model.UsageAxis
import com.demeter.domain.model.UsageWindow
import com.demeter.domain.model.WindowKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

class DashboardPolicyTest {

    private val now: Instant = Instant.parse("2026-07-12T12:00:00Z")

    private fun window(
        id: String = "w",
        capacity: CapacityState,
        resetIn: Duration? = Duration.ofHours(12),
        observedAgo: Duration = Duration.ofMinutes(5),
        duration: Duration? = Duration.ofHours(5),
    ) = UsageWindow(
        id = id, accountId = "a", label = "L", kind = WindowKind.SESSION,
        capacity = capacity, resetAt = resetIn?.let { now.plus(it) },
        windowDuration = duration, observedAt = now.minus(observedAgo),
        source = SourceType.MANUAL, confirmation = ConfirmationState.USER_EDITED,
    )

    @Test
    fun `usage axis reflects capacity at risk semantics`() {
        // 60% remaining, resets in 3h → about to lose it → URGENT
        assertEquals(UsageAxis.URGENT, DashboardPolicy.usageAxis(window(capacity = CapacityState.Known(60), resetIn = Duration.ofHours(3)), now))
        // 60% remaining, resets in 20h → USE_SOON
        assertEquals(UsageAxis.USE_SOON, DashboardPolicy.usageAxis(window(capacity = CapacityState.Known(60), resetIn = Duration.ofHours(20)), now))
        // 60% remaining, resets in 3 days → HEALTHY
        assertEquals(UsageAxis.HEALTHY, DashboardPolicy.usageAxis(window(capacity = CapacityState.Known(60), resetIn = Duration.ofHours(72)), now))
        // 5% remaining, resets in 3h → nothing meaningful to lose → HEALTHY
        assertEquals(UsageAxis.HEALTHY, DashboardPolicy.usageAxis(window(capacity = CapacityState.Known(5), resetIn = Duration.ofHours(3)), now))
        assertEquals(UsageAxis.EXHAUSTED, DashboardPolicy.usageAxis(window(capacity = CapacityState.Exhausted), now))
        assertEquals(UsageAxis.EXHAUSTED, DashboardPolicy.usageAxis(window(capacity = CapacityState.Known(0)), now))
        assertEquals(UsageAxis.UNKNOWN, DashboardPolicy.usageAxis(window(capacity = CapacityState.UnknownLimit()), now))
        assertEquals(UsageAxis.RESET_PASSED, DashboardPolicy.usageAxis(window(capacity = CapacityState.Known(40), resetIn = Duration.ofHours(-1)), now))
    }

    @Test
    fun `a reset the screen gave only by date has not passed until that day is over`() {
        val zone = ZoneId.of("America/New_York")
        val midnight = Instant.parse("2026-07-12T04:00:00Z") // the screen said "resets on July 12"
        val muse = window(capacity = CapacityState.Known(37), resetIn = null).copy(resetAt = midnight, resetTimeShown = false)
        // 8 AM on July 12: it may reset any moment, so what is left is still at risk.
        assertEquals(UsageAxis.URGENT, DashboardPolicy.usageAxis(muse, now, zone))
        assertEquals(UsageAxis.RESET_PASSED, DashboardPolicy.usageAxis(muse, Instant.parse("2026-07-13T04:00:01Z"), zone))
    }

    @Test
    fun `freshness ttl follows min-max-quarter rule`() {
        assertEquals(Duration.ofMinutes(75), FreshnessPolicy.ttl(Duration.ofHours(5)))
        assertEquals(Duration.ofHours(6), FreshnessPolicy.ttl(Duration.ofDays(7)))
        assertEquals(Duration.ofMinutes(30), FreshnessPolicy.ttl(Duration.ofHours(1)))
        assertEquals(Duration.ofHours(2), FreshnessPolicy.ttl(null))
    }

    @Test
    fun `evidence axis buckets by ttl multiples`() {
        val w5h = { ago: Duration -> window(capacity = CapacityState.Known(50), observedAgo = ago) }
        assertEquals(EvidenceAxis.CURRENT, FreshnessPolicy.evidenceAxis(w5h(Duration.ofMinutes(60)).observedAt, Duration.ofHours(5), now))
        assertEquals(EvidenceAxis.AGING, FreshnessPolicy.evidenceAxis(w5h(Duration.ofMinutes(120)).observedAt, Duration.ofHours(5), now))
        assertEquals(EvidenceAxis.STALE, FreshnessPolicy.evidenceAxis(w5h(Duration.ofHours(8)).observedAt, Duration.ofHours(5), now))
    }

    @Test
    fun `suggested next picks highest capacity at risk and ignores unknown or exhausted`() {
        val urgent = window(id = "urgent", capacity = CapacityState.Known(70), resetIn = Duration.ofHours(2))
        val healthy = window(id = "healthy", capacity = CapacityState.Known(80), resetIn = Duration.ofDays(5))
        val unknown = window(id = "unknown", capacity = CapacityState.UnknownLimit())
        val exhausted = window(id = "gone", capacity = CapacityState.Exhausted)
        assertEquals("urgent", DashboardPolicy.suggestedNext(listOf(healthy, urgent, unknown, exhausted), now)?.id)
    }

    @Test
    fun `urgency weighs what is left against how soon it resets`() {
        fun score(left: Int, resetIn: Duration) =
            DashboardPolicy.capacityAtRisk(window(capacity = CapacityState.Known(left), resetIn = resetIn, duration = Duration.ofDays(7)), now)
        // More left wins at the same reset; a sooner reset wins at the same amount.
        assertTrue(score(68, Duration.ofDays(3)) > score(34, Duration.ofDays(3)))
        assertTrue(score(50, Duration.ofDays(1)) > score(50, Duration.ofDays(3)))
        // Smooth: no jump at a day or an hour boundary, and the trade-off goes both ways.
        assertEquals(score(60, Duration.ofHours(73)), score(60, Duration.ofHours(71)), 0.5)
        assertTrue(score(90, Duration.ofDays(4)) > score(15, Duration.ofHours(12)))
        assertTrue(score(40, Duration.ofHours(12)) > score(90, Duration.ofDays(4)))
    }

    @Test
    fun `the daily pace finishes the window by its reset`() {
        fun pace(left: Int, resetIn: Duration) = DashboardPolicy.percentPerDay(window(capacity = CapacityState.Known(left), resetIn = resetIn), now)
        assertEquals(20, pace(60, Duration.ofDays(3)))
        assertEquals(1, pace(2, Duration.ofDays(6)))
        assertNull(pace(60, Duration.ofHours(20)))
        assertNull(pace(0, Duration.ofDays(3)))
    }

    @Test
    fun `suggested next is null when nothing stands out`() {
        val quiet = window(capacity = CapacityState.Known(10), resetIn = Duration.ofDays(6))
        assertNull(DashboardPolicy.suggestedNext(listOf(quiet), now))
    }

    @Test
    fun `a date-only reset that is due today is capacity at risk, as its card says`() {
        val zone = ZoneId.of("America/New_York")
        // "resets on July 12", read at 8 AM on July 12: the card says "Use it — resets today".
        val muse = window(id = "muse", capacity = CapacityState.Known(60), resetIn = null)
            .copy(resetAt = Instant.parse("2026-07-12T04:00:00Z"), resetTimeShown = false)
        assertEquals(UsageAxis.URGENT, DashboardPolicy.usageAxis(muse, now, zone))
        assertTrue(DashboardPolicy.capacityAtRisk(muse, now, zone) > 0.0)
        assertEquals("muse", DashboardPolicy.suggestedNext(listOf(muse), now, zone)?.id)
        // Once that day is over, the figure belongs to an ended cycle: nothing is at risk.
        val nextDay = Instant.parse("2026-07-13T04:00:01Z")
        assertEquals(0.0, DashboardPolicy.capacityAtRisk(muse, nextDay, zone), 0.0)
        assertNull(DashboardPolicy.suggestedNext(listOf(muse), nextDay, zone))
    }

    @Test
    fun `an old reading counts for half`() {
        val stale = window(id = "stale", capacity = CapacityState.Known(90), resetIn = Duration.ofHours(3), observedAgo = Duration.ofHours(10))
        val current = window(id = "current", capacity = CapacityState.Known(60), resetIn = Duration.ofHours(3))
        assertEquals(EvidenceAxis.STALE, DashboardPolicy.windowStatus(stale, now).evidence)
        assertEquals("current", DashboardPolicy.suggestedNext(listOf(stale, current), now)?.id)
        // Alone, it may still be worth a look; the banner shows how old it is.
        assertEquals("stale", DashboardPolicy.suggestedNext(listOf(stale), now)?.id)
    }

    @Test
    fun `windows whose figure is not this cycle's are never at risk or suggested`() {
        val zone = ZoneId.of("America/New_York")
        val passedTimed = window(id = "timed", capacity = CapacityState.Known(80), resetIn = Duration.ofMinutes(-1))
        val passedDateOnly = window(id = "date", capacity = CapacityState.Known(80), resetIn = null)
            .copy(resetAt = Instant.parse("2026-07-11T04:00:00Z"), resetTimeShown = false)
        // A STARTS_ON_USE session after its reset is left as recorded (never projected).
        val startsOnUse = window(id = "session", capacity = CapacityState.Known(95), resetIn = Duration.ofHours(-2))
        val projected = window(id = "projected", capacity = CapacityState.UnknownLimit("not observed this cycle"), resetIn = Duration.ofHours(2))
            .copy(projection = Projection(now.minus(Duration.ofDays(7)), 1, CadenceBasis.VENDOR_DOCUMENTED))
        val noReset = window(id = "rolling", capacity = CapacityState.Known(90), resetIn = null)
        val exhausted = window(id = "gone", capacity = CapacityState.Exhausted, resetIn = Duration.ofHours(1))
        val all = listOf(passedTimed, passedDateOnly, startsOnUse, projected, noReset, exhausted)
        assertEquals(
            listOf(UsageAxis.RESET_PASSED, UsageAxis.RESET_PASSED, UsageAxis.RESET_PASSED, UsageAxis.UNKNOWN, UsageAxis.HEALTHY, UsageAxis.EXHAUSTED),
            all.map { DashboardPolicy.usageAxis(it, now, zone) },
        )
        all.forEach { assertEquals(it.id, 0.0, DashboardPolicy.capacityAtRisk(it, now, zone), 0.0) }
        assertNull(DashboardPolicy.suggestedNext(all, now, zone))
    }
}
