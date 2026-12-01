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
    ): ResetCadence = ResetCadence.UNKNOWN
}

/** Rolls windows across resets. Pure: the caller supplies `now`. */
object CyclePolicy {

    /**
     * The window as it stands at [now]. Unchanged when its reset is still ahead, unknown,
     * or not projectable; otherwise rolled to the cycle containing [now], with capacity
     * replaced by "not observed this cycle" and [UsageWindow.projection] set.
     */
    fun current(window: UsageWindow, cadence: ResetCadence, now: Instant): UsageWindow = window

    /**
     * When fresh evidence reports [observedResetAt] for a window last anchored at
     * [previousResetAt], returns how far the reset moved versus the projection, or null
     * when it agrees (within tolerance) or the cadence is not projectable.
     */
    fun anchorShift(
        previousResetAt: Instant,
        cadence: ResetCadence,
        observedResetAt: Instant,
    ): Duration? = null
}
