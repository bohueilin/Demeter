package com.demeter.domain.model

import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/**
 * Card status is modeled as concurrent orthogonal axes, not one flat enum.
 * A card can be exhausted AND stale AND manual AND notification-blocked at once.
 */
enum class UsageAxis {
    /** Capacity remains and the reset is not imminent. */
    HEALTHY,

    /** Meaningful capacity remains and the reset is within a day — plan to use it. */
    USE_SOON,

    /** Meaningful capacity remains and the reset is within hours — about to be lost. */
    URGENT,

    /** No usable capacity remains for this window. */
    EXHAUSTED,

    /** The stored reset time has passed; the window likely rolled over. */
    RESET_PASSED,

    /** Remaining usage is not available for this window. */
    UNKNOWN,
}

enum class EvidenceAxis(val displayLabel: String) {
    CURRENT("Current"),
    AGING("Aging"),
    STALE("Stale"),
}

enum class ReminderHealthAxis {
    /** At least one enabled rule and notifications can post. */
    ACTIVE,

    /** No enabled reminder rule for this account. */
    NONE,

    /** Rules exist but Android notifications are denied or the channel is blocked. */
    BLOCKED,
}

object FreshnessPolicy {
    private val MIN_TTL: Duration = Duration.ofMinutes(30)
    private val MAX_TTL: Duration = Duration.ofHours(6)
    private val UNKNOWN_DURATION_TTL: Duration = Duration.ofHours(2)

    /** freshness_ttl = min(6h, max(30m, 25% of known window duration)); 2h when duration unknown. */
    fun ttl(windowDuration: Duration?): Duration {
        if (windowDuration == null) return UNKNOWN_DURATION_TTL
        val quarter = windowDuration.dividedBy(4)
        return minOf(MAX_TTL, maxOf(MIN_TTL, quarter))
    }

    fun evidenceAxis(observedAt: Instant, windowDuration: Duration?, now: Instant): EvidenceAxis {
        val age = Duration.between(observedAt, now)
        val ttl = ttl(windowDuration)
        return when {
            age <= ttl -> EvidenceAxis.CURRENT
            age <= ttl.multipliedBy(3) -> EvidenceAxis.AGING
            else -> EvidenceAxis.STALE
        }
    }

    fun isCurrent(window: UsageWindow, now: Instant): Boolean =
        evidenceAxis(window.observedAt, window.effectiveDuration, now) == EvidenceAxis.CURRENT
}

data class WindowStatus(
    val window: UsageWindow,
    val usage: UsageAxis,
    val evidence: EvidenceAxis,
)

object DashboardPolicy {
    private val URGENT_HORIZON: Duration = Duration.ofHours(6)
    private val USE_SOON_HORIZON: Duration = Duration.ofHours(24)
    private const val MEANINGFUL_REMAINING_PERCENT = 20

    /** [zone] only matters for a date-only reset: it has passed once that local day is over. */
    fun usageAxis(window: UsageWindow, now: Instant, zone: ZoneId = ZoneId.systemDefault()): UsageAxis {
        val resetAt = window.resetAt
        if (window.resetHasPassed(now, zone)) return UsageAxis.RESET_PASSED
        return when (val cap = window.capacity) {
            is CapacityState.Exhausted -> UsageAxis.EXHAUSTED
            is CapacityState.UnknownLimit -> UsageAxis.UNKNOWN
            is CapacityState.Known -> {
                if (cap.remainingPercent <= 0) return UsageAxis.EXHAUSTED
                if (resetAt == null) return UsageAxis.HEALTHY
                val untilReset = Duration.between(now, resetAt)
                val meaningful = cap.remainingPercent >= MEANINGFUL_REMAINING_PERCENT
                when {
                    meaningful && untilReset <= URGENT_HORIZON -> UsageAxis.URGENT
                    meaningful && untilReset <= USE_SOON_HORIZON -> UsageAxis.USE_SOON
                    else -> UsageAxis.HEALTHY
                }
            }
        }
    }

    fun windowStatus(window: UsageWindow, now: Instant): WindowStatus = WindowStatus(
        window = window,
        usage = usageAxis(window, now),
        evidence = FreshnessPolicy.evidenceAxis(window.observedAt, window.effectiveDuration, now),
    )

    /**
     * How urgently to use a window: what is left, divided by the days until it resets (plus one,
     * so the last hours don't run off to infinity). 68% left with 3 days to go scores 17; 34%
     * with 6 days, 5; 90% resetting tomorrow, 45. The one score behind the card order, the
     * "Suggested next" banner and the widget. Zero when nothing would be lost at a known reset.
     */
    fun capacityAtRisk(window: UsageWindow, now: Instant, zone: ZoneId = ZoneId.systemDefault()): Double {
        val cap = window.capacity as? CapacityState.Known ?: return 0.0
        val resetAt = window.resetAt ?: return 0.0
        // A date-only reset may come at any moment of its day: until that day is over (as
        // usageAxis judges it) what is left is still at risk, and most urgently so.
        if (window.resetHasPassed(now, zone) || cap.remainingPercent <= 0) return 0.0
        val score = cap.remainingPercent / (1.0 + daysLeft(resetAt, now))
        // Usage only grows within a cycle, so an old reading overstates what is left.
        val stale = FreshnessPolicy.evidenceAxis(window.observedAt, window.effectiveDuration, now) == EvidenceAxis.STALE
        return if (stale) score * STALE_DISCOUNT else score
    }

    /** Percent a day that would use the window up by its reset; null under a day, or with nothing to use. */
    fun percentPerDay(window: UsageWindow, now: Instant, zone: ZoneId = ZoneId.systemDefault()): Int? {
        if (capacityAtRisk(window, now, zone) <= 0.0) return null
        val days = daysLeft(window.resetAt ?: return null, now)
        if (days < 1) return null
        return Math.round((window.capacity as CapacityState.Known).remainingPercent / days).toInt().coerceAtLeast(1)
    }

    private fun daysLeft(resetAt: Instant, now: Instant): Double =
        Duration.between(now, resetAt).toMinutes().coerceAtLeast(0) / (24 * 60.0)

    /** The window to use next, if any stands out: the highest [capacityAtRisk]. */
    fun suggestedNext(windows: List<UsageWindow>, now: Instant, zone: ZoneId = ZoneId.systemDefault()): UsageWindow? =
        windows.filter { capacityAtRisk(it, now, zone) >= WORTH_SUGGESTING }.maxByOrNull { capacityAtRisk(it, now, zone) }

    private const val STALE_DISCOUNT = 0.5
    private const val WORTH_SUGGESTING = 5.0
}
