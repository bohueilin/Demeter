package com.demeter.domain

import com.demeter.domain.model.CadenceBasis
import com.demeter.domain.model.CadenceKind
import com.demeter.domain.model.CapacityState
import com.demeter.domain.model.ConfirmationState
import com.demeter.domain.model.CyclePolicy
import com.demeter.domain.model.Projection
import com.demeter.domain.model.ResetCadence
import com.demeter.domain.model.SourceType
import com.demeter.domain.model.UsageWindow
import com.demeter.domain.model.WindowKind
import com.demeter.domain.model.WindowState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Duration
import java.time.Instant

class CyclePolicyTest {

    private val week: Duration = Duration.ofDays(7)
    private val reset: Instant = Instant.parse("2026-11-24T16:00:00Z")
    private val observed: Instant = reset.minus(Duration.ofDays(2))

    private val documented = ResetCadence(CadenceKind.FIXED_ANCHOR, week, CadenceBasis.VENDOR_DOCUMENTED)
    private val learned = ResetCadence(CadenceKind.FIXED_ANCHOR, week, CadenceBasis.LEARNED)
    private val startsOnUse = ResetCadence(CadenceKind.STARTS_ON_USE, Duration.ofHours(5), CadenceBasis.VENDOR_DOCUMENTED)

    private fun window(
        capacity: CapacityState = CapacityState.Known(40),
        resetAt: Instant? = reset,
    ) = UsageWindow(
        id = "win1", accountId = "acct1", label = "Weekly", kind = WindowKind.WEEKLY,
        capacity = capacity, resetAt = resetAt, windowDuration = week, observedAt = observed,
        source = SourceType.SCREENSHOT, confirmation = ConfirmationState.UNREVIEWED,
    )

    private val notObserved = CapacityState.UnknownLimit("not observed this cycle")

    // ---- current ----

    @Test
    fun `a reset still ahead is left as observed`() {
        assertEquals(window(), CyclePolicy.current(window(), documented, reset.minusSeconds(1)))
    }

    @Test
    fun `an unknown reset or a cadence that cannot project is left as observed`() {
        val after = reset.plus(Duration.ofHours(1))
        assertEquals(window(resetAt = null), CyclePolicy.current(window(resetAt = null), documented, after))
        val unprojectable = listOf(
            ResetCadence.UNKNOWN,
            startsOnUse,
            ResetCadence(CadenceKind.ROLLING_NO_RESET, null, CadenceBasis.VENDOR_DOCUMENTED),
            ResetCadence(CadenceKind.FIXED_ANCHOR, week, CadenceBasis.NONE),
        )
        for (cadence in unprojectable) {
            assertEquals(cadence.toString(), window(), CyclePolicy.current(window(), cadence, after))
        }
    }

    @Test
    fun `a passed fixed reset rolls to the next cycle without carrying a percentage`() {
        val projected = CyclePolicy.current(window(), documented, reset.plus(Duration.ofHours(1)))
        assertEquals(reset.plus(week), projected.resetAt)
        assertEquals(notObserved, projected.capacity)
        assertEquals(Projection(lastObservedReset = reset, cyclesAhead = 1, basis = CadenceBasis.VENDOR_DOCUMENTED), projected.projection)
        // Evidence age stays honest: the observation time is the screenshot's, not the projection's.
        assertEquals(observed, projected.observedAt)
        // Nothing else about the window changes.
        assertEquals(
            window().copy(resetAt = reset.plus(week), capacity = notObserved, projection = projected.projection),
            projected,
        )
    }

    @Test
    fun `exhausted capacity is not carried across a reset either`() {
        val projected = CyclePolicy.current(window(CapacityState.Exhausted), documented, reset.plusSeconds(1))
        assertEquals(notObserved, projected.capacity)
    }

    @Test
    fun `the reset instant itself already belongs to the next cycle`() {
        val atReset = CyclePolicy.current(window(), documented, reset)
        assertEquals(reset.plus(week), atReset.resetAt)
        assertEquals(1, atReset.projection!!.cyclesAhead)

        assertEquals(reset.plus(week), CyclePolicy.current(window(), documented, reset.plus(week).minusSeconds(1)).resetAt)

        val atSecond = CyclePolicy.current(window(), documented, reset.plus(week))
        assertEquals(reset.plus(week.multipliedBy(2)), atSecond.resetAt)
        assertEquals(2, atSecond.projection!!.cyclesAhead)
    }

    @Test
    fun `unobserved cycles roll forward whole periods from the last observed reset`() {
        val projected = CyclePolicy.current(window(), learned, reset.plus(Duration.ofDays(20)))
        assertEquals(reset.plus(Duration.ofDays(21)), projected.resetAt)
        assertEquals(Projection(reset, 3, CadenceBasis.LEARNED), projected.projection)
    }

    @Test
    fun `projection stops after eight unobserved cycles`() {
        val eighth = CyclePolicy.current(window(), documented, reset.plus(week.multipliedBy(8)).minusSeconds(1))
        assertEquals(8, eighth.projection!!.cyclesAhead)
        assertEquals(reset.plus(week.multipliedBy(8)), eighth.resetAt)
        // A ninth cycle would be a guess: the stored, passed reset is shown as it was.
        assertEquals(window(), CyclePolicy.current(window(), documented, reset.plus(week.multipliedBy(8))))
    }

    @Test
    fun `window state at a moment is the current cycle`() {
        val state = WindowState(window(), documented)
        val now = reset.plus(Duration.ofDays(1))
        assertEquals(CyclePolicy.current(window(), documented, now), state.at(now))
        assertEquals(reset.plus(week), state.at(now).resetAt)
        assertEquals(window(), state.at(reset.minusSeconds(60)))
        assertEquals(window(), WindowState(window(), ResetCadence.UNKNOWN).at(now))
    }

    // ---- anchorShift ----

    @Test
    fun `a reset that lands on the projected cycle is not a shift`() {
        assertNull(CyclePolicy.anchorShift(reset, documented, reset))
        assertNull(CyclePolicy.anchorShift(reset, documented, reset.plus(week)))
        assertNull(CyclePolicy.anchorShift(reset, documented, reset.plus(week.multipliedBy(3))))
        assertNull(CyclePolicy.anchorShift(reset, learned, reset.plus(week).plus(Duration.ofMinutes(10))))
        assertNull(CyclePolicy.anchorShift(reset, documented, reset.plus(week).minus(Duration.ofMinutes(10))))
    }

    @Test
    fun `a reset beyond ten minutes off the projection is a signed shift`() {
        assertEquals(Duration.ofMinutes(11), CyclePolicy.anchorShift(reset, documented, reset.plus(week).plus(Duration.ofMinutes(11))))
        assertEquals(Duration.ofHours(2), CyclePolicy.anchorShift(reset, documented, reset.plus(week).plus(Duration.ofHours(2))))
        assertEquals(Duration.ofDays(-1), CyclePolicy.anchorShift(reset, documented, reset.plus(Duration.ofDays(6))))
        assertEquals(Duration.ofMinutes(-11), CyclePolicy.anchorShift(reset, documented, reset.minus(Duration.ofMinutes(11))))
    }

    @Test
    fun `no shift is reported for a cadence that does not project`() {
        assertNull(CyclePolicy.anchorShift(reset, ResetCadence.UNKNOWN, reset.plus(Duration.ofHours(3))))
        assertNull(CyclePolicy.anchorShift(reset, startsOnUse, reset.plus(Duration.ofHours(3))))
    }
}
