import Foundation

public enum EvidenceAxis: Sendable { case current, aging, stale }

public enum FreshnessPolicy {
    /// A quarter of the limit's length, between 30 minutes and 6 hours; 2 hours when it has no length.
    static func ttl(_ duration: TimeInterval?) -> TimeInterval {
        guard let duration else { return 2 * .hour }
        return min(6 * .hour, max(30 * .minute, duration / 4))
    }

    static func axis(observedAt: Date, duration: TimeInterval?, now: Date) -> EvidenceAxis {
        let age = now.timeIntervalSince(observedAt)
        if age <= ttl(duration) { return .current }
        return age <= ttl(duration) * 3 ? .aging : .stale
    }

    public static func axis(of window: UsageWindow, now: Date) -> EvidenceAxis {
        axis(observedAt: window.observedAt, duration: window.effectiveDuration, now: now)
    }

    /// Whether the number may be acted on without a new look. The Mac asks some tools only every
    /// 8 hours, so its long limits stay current a little longer than that.
    public static func isCurrent(_ window: UsageWindow, now: Date) -> Bool {
        let usual = ttl(window.effectiveDuration)
        let isLongFromMac = window.source == .mac && usual == ttl(7 * .day)
        return now.timeIntervalSince(window.observedAt) <= (isLongFromMac ? 9 * .hour : usual)
    }
}

enum DashboardPolicy {
    /// How urgently to use a limit: what is left, divided by the days until it resets (plus one, so
    /// the last hours don't run off to infinity). 68% left with 3 days to go scores 17; 34% with 6
    /// days, 5; 90% resetting tomorrow, 45. Zero when nothing would be lost at a known reset.
    static func capacityAtRisk(_ window: UsageWindow, now: Date, zone: TimeZone) -> Double {
        guard case .known(let percent) = window.capacity, percent > 0, let resetAt = window.resetAt,
              !window.resetHasPassed(now: now, zone: zone) else { return 0 }
        let score = Double(percent) / (1 + daysLeft(until: resetAt, now: now))
        // Usage only grows within a cycle, so an old number overstates what is left.
        return FreshnessPolicy.axis(of: window, now: now) == .stale ? score / 2 : score
    }

    /// Percent a day that would use the limit up by its reset; nil under a day, or with nothing to use.
    static func percentPerDay(_ window: UsageWindow, now: Date, zone: TimeZone) -> Int? {
        guard capacityAtRisk(window, now: now, zone: zone) > 0,
              let percent = window.percentLeft, let resetAt = window.resetAt else { return nil }
        let days = daysLeft(until: resetAt, now: now)
        return days < 1 ? nil : max(1, Int((Double(percent) / days).rounded()))
    }

    /// The limit to use next, if any stands out.
    static func suggestedNext(_ windows: [UsageWindow], now: Date, zone: TimeZone) -> UsageWindow? {
        let worthSuggesting = 5.0
        return windows
            .map { (window: $0, score: capacityAtRisk($0, now: now, zone: zone)) }
            .filter { $0.score >= worthSuggesting }
            .max { $0.score < $1.score }?.window
    }

    /// In whole minutes, and never negative.
    private static func daysLeft(until resetAt: Date, now: Date) -> Double {
        max(0, (resetAt.timeIntervalSince(now) / .minute).rounded(.towardZero)) / (24 * 60)
    }
}
