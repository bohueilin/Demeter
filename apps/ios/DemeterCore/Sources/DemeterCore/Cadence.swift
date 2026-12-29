import Foundation

/// How a limit's reset repeats.
public enum CadenceKind: Sendable {
    /// Resets at a fixed time per account, every period (Claude weekly).
    case fixedAnchor
    /// A new period starts on first use after the last one ends, so it can't be known before.
    case startsOnUse
    /// Comes back little by little; there is no reset (Perplexity Deep Research).
    case rollingNoReset
    /// Neither documented nor learned: the reset is used once and never rolled forward.
    case unknown
}

/// Why Demeter believes a cadence.
public enum CadenceBasis: String, Codable, Sendable {
    case vendorDocumented, learned, none
}

public struct ResetCadence: Equatable, Sendable {
    public var kind: CadenceKind
    public var period: TimeInterval?
    public var basis: CadenceBasis

    public static let unknown = ResetCadence(kind: .unknown, period: nil, basis: .none)

    /// The period to roll forward by; nil when that would be a guess.
    var projectablePeriod: TimeInterval? { kind == .fixedAnchor && basis != .none ? period : nil }
}

/// Marks a cycle nobody has seen yet: the last reset seen, plus `cyclesAhead` periods.
public struct Projection: Codable, Equatable, Sendable {
    public let lastObservedReset: Date
    public let cyclesAhead: Int
    public let basis: CadenceBasis
}

/// Two reset readings this close are the same reset (pages round to the minute, clocks differ).
let resetTolerance: TimeInterval = 10 * .minute

private let week: TimeInterval = 7 * .day

/// The time between two reset readings. Date-only readings sit at local midnight, which moves an
/// hour when daylight saving changes, so those are compared as calendar days.
private func resetGap(from: Date, to: Date, dateOnly: Bool, zone: TimeZone) -> TimeInterval {
    dateOnly ? TimeInterval(zone.days(from: from, to: to)) * .day : to.timeIntervalSince(from)
}

private func nearestWhole(_ value: Double) -> Double { (value + 0.5).rounded(.down) }

/// Decides a limit's cadence from what the provider documents and the limit's own past resets.
enum CadencePolicy {

    /// - Parameter observedResets: every reset read for this limit, oldest first; repeats are expected.
    static func cadence(
        for provider: Provider, _ window: UsageWindow, observedResets: [Date], zone: TimeZone
    ) -> ResetCadence {
        switch provider {
        case .anthropic: anthropic(window, history(window, observedResets, zone))
        case .openai: openai(window)
        case .perplexity: perplexity(window)
        case .google, .muse: learned(window, history(window, observedResets, zone))
        }
    }

    /// "Weekly limits reset at a fixed time each week that is assigned to your account." The rules
    /// changed repeatedly in 2026, so two misses in a row stop the projection; one does not.
    /// The 5-hour session starts at the first message.
    private static func anthropic(_ window: UsageWindow, _ history: History) -> ResetCadence {
        switch window.kind {
        case .weekly:
            history.lastTwoGapsWeekly == [false, false] && !history.oneOutlier
                ? .unknown : ResetCadence(kind: .fixedAnchor, period: week, basis: .vendorDocumented)
        case .session: ResetCadence(kind: .startsOnUse, period: 5 * .hour, basis: .vendorDocumented)
        case .monthly, .credits, .custom: .unknown
        }
    }

    /// The next reset is read, never worked out: OpenAI can move it.
    private static func openai(_ window: UsageWindow) -> ResetCadence {
        switch window.kind {
        case .session, .weekly, .monthly:
            ResetCadence(kind: .startsOnUse, period: window.effectiveDuration, basis: .vendorDocumented)
        case .credits, .custom: .unknown
        }
    }

    /// Deep Research comes back gradually with no reset date; the weekly "Computer" limit starts at
    /// first use after the last one ends.
    private static func perplexity(_ window: UsageWindow) -> ResetCadence {
        if window.label.has("research") {
            return ResetCadence(kind: .rollingNoReset, period: nil, basis: .vendorDocumented)
        }
        return window.kind == .weekly
            ? ResetCadence(kind: .startsOnUse, period: week, basis: .vendorDocumented) : .unknown
    }

    /// Nothing is documented: roll forward only once three different resets agree.
    private static func learned(_ window: UsageWindow, _ history: History) -> ResetCadence {
        window.kind == .weekly && history.lastTwoGapsWeekly == [true, true]
            ? ResetCadence(kind: .fixedAnchor, period: week, basis: .learned) : .unknown
    }

    private struct History {
        /// For each of the last two gaps between different resets: is it one or more whole weeks?
        let lastTwoGapsWeekly: [Bool]
        /// One bad reading between two on-schedule ones misses twice, going in and coming out, but
        /// it is one miss.
        let oneOutlier: Bool
    }

    private static func history(_ window: UsageWindow, _ observedResets: [Date], _ zone: TimeZone) -> History {
        func gap(_ a: Date, _ b: Date) -> TimeInterval {
            resetGap(from: a, to: b, dateOnly: !window.resetTimeShown, zone: zone)
        }
        func wholeWeeksApart(_ a: Date, _ b: Date, atLeast minWeeks: Double) -> Bool {
            let weeks = nearestWhole(gap(a, b) / week)
            return weeks >= minWeeks && abs(gap(a, b) - weeks * week) <= resetTolerance
        }
        // Every update within a cycle reads the same reset again: keep the last reading of each run.
        let distinct = observedResets.enumerated().filter { i, reset in
            i == observedResets.count - 1 || abs(gap(reset, observedResets[i + 1])) > resetTolerance
        }.map(\.element)
        return History(
            lastTwoGapsWeekly: zip(distinct, distinct.dropFirst()).map { wholeWeeksApart($0, $1, atLeast: 1) }.suffix(2),
            oneOutlier: distinct.count >= 3
                && wholeWeeksApart(distinct[distinct.count - 3], distinct[distinct.count - 1], atLeast: 0)
        )
    }
}

/// Rolls limits across resets.
enum CyclePolicy {

    /// Two months of weekly cycles nobody looked at: beyond this it is a guess.
    private static let maxCyclesAhead = 8

    /// The limit as it stands at `now`. Unchanged while its reset may still be ahead, is unknown, or
    /// can't be rolled forward; otherwise moved to the cycle containing `now`, amount unknown.
    static func current(_ window: UsageWindow, _ cadence: ResetCadence, now: Date, zone: TimeZone) -> UsageWindow {
        guard let resetAt = window.resetAt, let period = cadence.projectablePeriod,
              window.resetHasPassed(now: now, zone: zone) else { return window }
        let cycles: Int
        let nextReset: Date
        if window.resetTimeShown {
            // The reset itself already starts the next cycle.
            cycles = Int(now.timeIntervalSince(resetAt) / period) + 1
            nextReset = resetAt + Double(cycles) * period
        } else {
            // The first cycle whose reset day is not over yet, in calendar days, so it stays on
            // midnight when daylight saving changes.
            let periodDays = Int(period / .day)
            cycles = (zone.days(from: resetAt, to: now) + periodDays - 1) / periodDays
            nextReset = zone.adding(days: periodDays * cycles, to: resetAt)
        }
        guard cycles <= maxCyclesAhead else { return window }
        var next = window
        next.resetAt = nextReset
        next.capacity = .unknown
        next.projection = Projection(lastObservedReset: resetAt, cyclesAhead: cycles, basis: cadence.basis)
        return next
    }

    /// How far a newly read reset moved from where the last one put it; nil when it agrees, or when
    /// the cadence says nothing about it.
    /// - Parameter dateOnly: both readings gave only a date.
    static func anchorShift(
        from previous: Date, _ cadence: ResetCadence, to observed: Date, dateOnly: Bool, zone: TimeZone
    ) -> TimeInterval? {
        guard let period = cadence.projectablePeriod else { return nil }
        let gap = resetGap(from: previous, to: observed, dateOnly: dateOnly, zone: zone)
        let shift = gap - nearestWhole(gap / period) * period
        return abs(shift) > resetTolerance ? shift : nil
    }
}
