package com.demeter.domain.model

import java.time.Duration
import java.time.Instant
import java.time.ZoneId

enum class EvidenceAxis { CURRENT, AGING, STALE }

object FreshnessPolicy {
    private val MIN_TTL: Duration = Duration.ofMinutes(30)
    private val MAX_TTL: Duration = Duration.ofHours(6)
    private val MAC_TTL: Duration = Duration.ofHours(9)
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

    /**
     * Whether the number may be acted on without a new look. The Mac asks some tools only every
     * 8 hours, so its long limits stay current a little longer than that.
     */
    fun isCurrent(window: UsageWindow, now: Instant): Boolean {
        val usual = ttl(window.effectiveDuration)
        val isLongFromMac = window.source == SourceType.BRIDGE && usual == MAX_TTL
        return Duration.between(window.observedAt, now) <= if (isLongFromMac) MAC_TTL else usual
    }
}

object DashboardPolicy {
    /**
     * How urgently to use a window: what is left, divided by the days until it resets (plus one,
     * so the last hours don't run off to infinity). 68% left with 3 days to go scores 17; 34%
     * with 6 days, 5; 90% resetting tomorrow, 45. The one score behind "Use next", the order
     * of the list and the widget. Zero when nothing would be lost at a known reset.
     */
    fun capacityAtRisk(window: UsageWindow, now: Instant, zone: ZoneId = ZoneId.systemDefault()): Double {
        val cap = window.capacity as? CapacityState.Known ?: return 0.0
        val resetAt = window.resetAt ?: return 0.0
        // A date-only reset may come at any moment of its day: until that day is over what is
        // left is still at risk, and most urgently so.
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
