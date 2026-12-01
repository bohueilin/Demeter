package com.demeter.domain.model

import java.time.Duration
import java.time.Instant

/** How a window's reset recurs — the fact the Reset Schedule Engine stands on. */
enum class CadenceKind {
    /** Resets at a fixed per-account anchor; next = anchor + n × period (Claude weekly). */
    FIXED_ANCHOR,

    /** A new period starts on first use after the previous one ends; unknowable until used. */
    STARTS_ON_USE,

    /** Capacity recovers gradually; no reset time exists (Perplexity Deep Research). */
    ROLLING_NO_RESET,

    /** Neither documented nor learned: the stored reset is used once and never projected. */
    UNKNOWN,
}

/** Why Demeter believes a cadence. Only VENDOR_DOCUMENTED and LEARNED may drive projection. */
enum class CadenceBasis { VENDOR_DOCUMENTED, LEARNED, NONE }

data class ResetCadence(
    val kind: CadenceKind,
    val period: Duration?,
    val basis: CadenceBasis,
) {
    val projectable: Boolean
        get() = kind == CadenceKind.FIXED_ANCHOR && period != null && basis != CadenceBasis.NONE

    companion object {
        val UNKNOWN = ResetCadence(CadenceKind.UNKNOWN, null, CadenceBasis.NONE)
    }
}

/**
 * Marks a projected cycle: [lastObservedReset] is the reset the user (or the bridge) actually
 * saw; the window's resetAt is that anchor plus [cyclesAhead] periods.
 */
data class Projection(
    val lastObservedReset: Instant,
    val cyclesAhead: Int,
    val basis: CadenceBasis,
)

/** Two reset readings this close are the same reset (minute-rounded screens, clock skew). */
internal val RESET_TOLERANCE: Duration = Duration.ofMinutes(10)

private val WEEK: Duration = Duration.ofDays(7)

/**
 * Decides a window's cadence from the provider's documented behaviour, refined by the
 * window's own reset history. Pure: no clock, no I/O.
 */
object CadencePolicy {

    /**
     * @param observedResets every reset instant this window's evidence has recorded, in
     *   observation order (oldest first); consecutive repeats are expected and allowed.
     */
    fun cadenceFor(
        provider: Provider,
        window: UsageWindow,
        observedResets: List<Instant>,
    ): ResetCadence {
        // Every update within a cycle re-records the same reset: keep the latest reading of each run.
        val distinct = observedResets.filterIndexed { i, reset ->
            i == observedResets.lastIndex || Duration.between(reset, observedResets[i + 1]).abs() > RESET_TOLERANCE
        }
        fun wholeWeeksApart(a: Instant, b: Instant, minWeeks: Long): Boolean {
            val gap = Duration.between(a, b)
            val weeks = Math.round(gap.toMillis().toDouble() / WEEK.toMillis())
            return weeks >= minWeeks && gap.minus(WEEK.multipliedBy(weeks)).abs() <= RESET_TOLERANCE
        }
        // For each of the last two gaps between distinct resets: is it one or more whole weeks?
        val lastTwoGapsWeekly = distinct.zipWithNext { a, b -> wholeWeeksApart(a, b, 1) }.takeLast(2)
        // One bad reading between two on-schedule ones (a misread later fixed, an undone import)
        // misses twice, going in and coming out, but it is one miss.
        val oneOutlier = distinct.size >= 3 && wholeWeeksApart(distinct[distinct.size - 3], distinct.last(), 0)

        return when (provider) {
            // "Weekly limits reset at a fixed time each week that is assigned to your account."
            // Rules changed repeatedly in 2026, so two consecutive off-schedule resets stop
            // projection; one miss keeps projecting from the latest reading.
            // The 5-hour session starts at the first message.
            Provider.ANTHROPIC -> when (window.kind) {
                WindowKind.WEEKLY ->
                    if (lastTwoGapsWeekly == listOf(false, false) && !oneOutlier) {
                        ResetCadence.UNKNOWN
                    } else {
                        ResetCadence(CadenceKind.FIXED_ANCHOR, WEEK, CadenceBasis.VENDOR_DOCUMENTED)
                    }
                WindowKind.SESSION ->
                    ResetCadence(CadenceKind.STARTS_ON_USE, Duration.ofHours(5), CadenceBasis.VENDOR_DOCUMENTED)
                else -> ResetCadence.UNKNOWN
            }
            // OpenAI: read the next refresh time, never calculate it — resets are server-mutable.
            Provider.OPENAI -> when (window.kind) {
                WindowKind.SESSION, WindowKind.WEEKLY, WindowKind.MONTHLY ->
                    ResetCadence(CadenceKind.STARTS_ON_USE, window.effectiveDuration, CadenceBasis.VENDOR_DOCUMENTED)
                else -> ResetCadence.UNKNOWN
            }
            // Deep Research recovers gradually with no reset date; the weekly "Computer"
            // window starts at first use after the previous one ends.
            Provider.PERPLEXITY -> when {
                window.label.contains("research", ignoreCase = true) ->
                    ResetCadence(CadenceKind.ROLLING_NO_RESET, null, CadenceBasis.VENDOR_DOCUMENTED)
                window.kind == WindowKind.WEEKLY ->
                    ResetCadence(CadenceKind.STARTS_ON_USE, WEEK, CadenceBasis.VENDOR_DOCUMENTED)
                else -> ResetCadence.UNKNOWN
            }
            // Anchors undocumented: project only once three distinct resets agree.
            Provider.GOOGLE, Provider.MUSE ->
                if (window.kind == WindowKind.WEEKLY && lastTwoGapsWeekly == listOf(true, true)) {
                    ResetCadence(CadenceKind.FIXED_ANCHOR, WEEK, CadenceBasis.LEARNED)
                } else {
                    ResetCadence.UNKNOWN
                }
        }
    }
}

/** Rolls windows across resets. Pure: the caller supplies `now`. */
object CyclePolicy {

    /** Two months of weekly cycles with no observation: beyond this a projection is a guess. */
    private const val MAX_CYCLES_AHEAD = 8

    /**
     * The window as it stands at [now]. Unchanged when its reset is still ahead, unknown,
     * or not projectable; otherwise rolled to the cycle containing [now], with capacity
     * replaced by "not observed this cycle" and [UsageWindow.projection] set.
     */
    fun current(window: UsageWindow, cadence: ResetCadence, now: Instant): UsageWindow {
        val resetAt = window.resetAt
        val period = cadence.period
        if (!cadence.projectable || period == null || resetAt == null || resetAt.isAfter(now)) return window
        // Smallest n >= 1 with resetAt + n·period after now: the reset instant itself starts the next cycle.
        val cycles = Duration.between(resetAt, now).toMillis() / period.toMillis() + 1
        if (cycles > MAX_CYCLES_AHEAD) return window
        return window.copy(
            resetAt = resetAt.plus(period.multipliedBy(cycles)),
            capacity = CapacityState.UnknownLimit("not observed this cycle"),
            projection = Projection(lastObservedReset = resetAt, cyclesAhead = cycles.toInt(), basis = cadence.basis),
        )
    }

    /**
     * When fresh evidence reports [observedResetAt] for a window last anchored at
     * [previousResetAt], returns how far the reset moved versus the projection, or null
     * when it agrees (within tolerance) or the cadence is not projectable.
     */
    fun anchorShift(
        previousResetAt: Instant,
        cadence: ResetCadence,
        observedResetAt: Instant,
    ): Duration? {
        val period = cadence.period
        if (!cadence.projectable || period == null) return null
        val n = Math.round(Duration.between(previousResetAt, observedResetAt).toMillis().toDouble() / period.toMillis())
        val shift = Duration.between(previousResetAt.plus(period.multipliedBy(n)), observedResetAt)
        return shift.takeIf { it.abs() > RESET_TOLERANCE }
    }
}
