import Foundation

/// What a reminder does when the number may be out of date.
public enum EvidencePolicy: String, Codable, CaseIterable, Sendable {
    case currentOnly, lastKnown

    public var displayLabel: String {
        switch self {
        case .currentOnly: "Stay quiet"
        case .lastKnown: "Remind me anyway"
        }
    }

    public var description: String {
        switch self {
        case .currentOnly: "No reminder when the number may be out of date."
        case .lastKnown: "The reminder says how old the number is."
        }
    }
}

/// When to remind about one limit. A limit has at most one rule.
public struct ReminderRule: Codable, Equatable, Identifiable, Sendable {
    /// The lead that means "when it resets": a notice that the limit is back, not a warning.
    public static let atReset = 0

    /// Every choice, in minutes before the reset, longest first.
    public static let leadChoices = [7, 6, 5, 4, 3, 2, 1].map { $0 * 24 * 60 } + [12, 8, 4, 2, 1].map { $0 * 60 } + [atReset]

    public let id: String
    public let accountId: String
    public let windowId: String
    public var leadMinutes: [Int]
    public var evidencePolicy: EvidencePolicy
    /// Also remind when the amount left isn't known. On unless turned off: the reset is the point of a
    /// reminder, so it still comes when the page showed no percentage ("Full reset").
    public var remindWhenUnknown: Bool
    /// No reminder when less than this is left (0 = any amount counts).
    public var minRemainingPercent: Int
    /// Quiet hours, in minutes past midnight; they may span it (22:00 to 7:00). Both or neither.
    public var quietStartMinuteOfDay: Int?
    public var quietEndMinuteOfDay: Int?
    public var enabled: Bool

    public init(
        id: String = UUID().uuidString, accountId: String, windowId: String, leadMinutes: [Int],
        evidencePolicy: EvidencePolicy = .lastKnown, remindWhenUnknown: Bool = true, minRemainingPercent: Int = 10,
        quietStartMinuteOfDay: Int? = nil, quietEndMinuteOfDay: Int? = nil, enabled: Bool = true
    ) {
        self.id = id
        self.accountId = accountId
        self.windowId = windowId
        self.leadMinutes = leadMinutes
        self.evidencePolicy = evidencePolicy
        self.remindWhenUnknown = remindWhenUnknown
        self.minRemainingPercent = minRemainingPercent
        self.quietStartMinuteOfDay = quietStartMinuteOfDay
        self.quietEndMinuteOfDay = quietEndMinuteOfDay
        self.enabled = enabled
    }

    /// The times most people want for a limit of this length: the quick choices behind the bell.
    public static func quickLeads(for limit: UsageWindow) -> [Int] {
        let short = limit.effectiveDuration.map { $0 < .day } ?? false
        return (short ? [120, 60] : [3 * 24 * 60, 2 * 24 * 60, 24 * 60]) + [atReset]
    }

    /// The reminders a new limit gets by itself, or nil. Weekly and monthly limits are the ones
    /// people lose by forgetting; the others reset every few hours or never, so it would be noise.
    static func automatic(accountId: String, windowId: String, kind: WindowKind) -> ReminderRule? {
        switch kind {
        case .weekly, .monthly:
            ReminderRule(accountId: accountId, windowId: windowId, leadMinutes: [24 * 60, atReset])
        case .session, .credits, .custom: nil
        }
    }
}

struct PlannedTrigger: Equatable {
    let logicalId: String
    let accountId: String
    let windowId: String
    let leadMinutes: Int
    let triggerAt: Date
    let resetAt: Date
    /// Set when quiet hours moved this trigger.
    let shiftedFrom: Date?
}

enum ReminderIntent: Equatable {
    /// Says how much is left, from a recent number.
    case allowance(left: Int)
    /// Points at the reset and asks for a new number; `left` is an old one, if there is one.
    case checkUsage(left: Int?)
    case resetHappened
}

enum DeliveryDecision: Equatable {
    case deliver(Delivery)
    case suppress(code: String, reason: String)

    struct Delivery: Equatable {
        let intent: ReminderIntent
        /// When the number behind the reminder was true.
        let asOf: Date
    }
}

/// Decides when reminders should come, and separately whether one still has something true to say.
enum ReminderPolicy {

    private static let minutesADay = 24 * 60
    private static let quietFloorBeforeReset: TimeInterval = 15 * .minute
    /// For a reset known only by its date: a reminder at midnight would wake people.
    private static let dateOnlyMorning = 9 * 60 // minutes past midnight
    /// "It has reset" is noise, not news, later than this.
    private static let atResetNoticeLimit: TimeInterval = 12 * .hour

    private static let resetChanged = DeliveryDecision.suppress(
        code: "reset_changed", reason: "The reset time changed after this reminder was scheduled."
    )

    static func logicalId(accountId: String, windowId: String, resetAt: Date, leadMinutes: Int) -> String {
        "demeter:\(accountId):\(windowId):\(resetAt.epochSecond):\(leadMinutes)"
    }

    /// Every trigger one rule should have at `now`, for the current cycle. The same input gives the
    /// same ids. An at-reset notice that quiet hours hold past its reset stays until it fires.
    ///
    /// For a reset known only by its date, warnings count whole days back from that day, and the
    /// at-reset notice waits until the day is over, when it is true. Both come in the morning.
    static func desiredTriggers(
        _ rule: ReminderRule, _ window: UsageWindow, _ cadence: ResetCadence, now: Date, zone: TimeZone
    ) -> [PlannedTrigger] {
        guard rule.enabled else { return [] }
        var triggers: [PlannedTrigger] = []
        let before = CyclePolicy.current(window, cadence, now: now - atResetNoticeLimit, zone: zone)
        if before.resetHasPassed(now: now, zone: zone), rule.leadMinutes.contains(ReminderRule.atReset) {
            triggers += plan(rule, before, leads: [ReminderRule.atReset], now: now, zone: zone)
        }
        let current = CyclePolicy.current(window, cadence, now: now, zone: zone)
        if !current.resetHasPassed(now: now, zone: zone) {
            triggers += plan(rule, current, leads: rule.leadMinutes, now: now, zone: zone)
        }
        return triggers
    }

    private static func plan(
        _ rule: ReminderRule, _ cycle: UsageWindow, leads: [Int], now: Date, zone: TimeZone
    ) -> [PlannedTrigger] {
        guard let resetAt = cycle.resetAt, let certainBy = cycle.resetCertainBy(zone: zone) else { return [] }
        return leads.compactMap { lead in
            let isNotice = lead == ReminderRule.atReset
            let target = isNotice ? certainBy : resetAt
            // Counted in calendar days, so it is nine o'clock even when the clocks change in between.
            let nominal = !cycle.resetTimeShown && lead % minutesADay == 0
                ? zone.moment(onDayOf: zone.adding(days: -lead / minutesADay, to: target), minute: dateOnlyMorning)
                : target - TimeInterval(lead) * .minute
            // A passed at-reset time survives only if quiet hours moved it after now (checked below).
            if !isNotice && nominal <= now { return nil }
            let effective = afterQuietHours(nominal, resetAt: resetAt, lead: lead, rule: rule, zone: zone)
            guard effective > now else { return nil }
            if isNotice && effective > certainBy + atResetNoticeLimit { return nil }
            return PlannedTrigger(
                logicalId: logicalId(accountId: rule.accountId, windowId: rule.windowId, resetAt: resetAt, leadMinutes: lead),
                accountId: rule.accountId, windowId: rule.windowId, leadMinutes: lead,
                triggerAt: effective, resetAt: resetAt, shiftedFrom: effective == nominal ? nil : nominal
            )
        }
    }

    /// A reminder inside quiet hours waits for their end, but a warning never comes later than 15
    /// minutes before the reset. An at-reset notice has no such hurry.
    private static func afterQuietHours(
        _ nominal: Date, resetAt: Date, lead: Int, rule: ReminderRule, zone: TimeZone
    ) -> Date {
        guard let start = rule.quietStartMinuteOfDay, let end = rule.quietEndMinuteOfDay else { return nominal }
        let minute = zone.minuteOfDay(nominal)
        let isQuiet = start <= end ? (start..<end).contains(minute) : minute >= start || minute < end
        guard isQuiet else { return nominal }

        let endToday = zone.moment(onDayOf: nominal, minute: end)
        let quietEnd = endToday > nominal ? endToday : zone.adding(days: 1, to: endToday)
        if lead == ReminderRule.atReset { return quietEnd }
        // Past the 15-minute mark already: keep the time it had.
        return max(nominal, min(quietEnd, resetAt - quietFloorBeforeReset))
    }

    /// What a reminder may say at `now`, judged by the latest number. Pass the limit as it was read;
    /// rolling it forward happens here.
    static func evaluate(
        _ rule: ReminderRule, _ window: UsageWindow, _ cadence: ResetCadence,
        expectedResetAt: Date, leadMinutes: Int, now: Date, zone: TimeZone
    ) -> DeliveryDecision {
        guard rule.enabled else {
            return .suppress(code: "rule_disabled", reason: "This reminder was turned off before delivery.")
        }
        // Does the latest number, rolled forward, still put a reset exactly here?
        let stillExpected =
            CyclePolicy.current(window, cadence, now: expectedResetAt - 1, zone: zone).resetAt == expectedResetAt
        let certainBy = window.resetTimeShown ? expectedResetAt : zone.startOfDay(expectedResetAt, plusDays: 1)

        if leadMinutes == ReminderRule.atReset {
            return evaluateNotice(
                window, expectedResetAt: expectedResetAt, certainBy: certainBy, stillExpected: stillExpected, now: now
            )
        }
        if expectedResetAt <= now {
            guard stillExpected else { return resetChanged }
            let reason = now < certainBy ? "The reset day has already begun." : "The limit has already reset."
            return .suppress(code: "reset_passed", reason: reason)
        }
        let current = CyclePolicy.current(window, cadence, now: now, zone: zone)
        guard current.resetAt == expectedResetAt else { return resetChanged }
        // Nothing was read this cycle: point at the reset, never say what is left.
        if current.projection != nil { return deliver(.checkUsage(left: nil), window) }
        return evaluateAmount(rule, window, now: now)
    }

    /// "It has reset" needs the reset to have happened: the latest number still puts it here, or a
    /// number read after it already shows the next period.
    private static func evaluateNotice(
        _ window: UsageWindow, expectedResetAt: Date, certainBy: Date, stillExpected: Bool, now: Date
    ) -> DeliveryDecision {
        let nextPeriodSeen = window.observedAt >= expectedResetAt
            && window.resetAt.map { $0 > expectedResetAt + resetTolerance } ?? false
        if !stillExpected && !nextPeriodSeen { return resetChanged }
        if now < certainBy && !nextPeriodSeen {
            return .suppress(code: "not_yet", reason: "The limit may not have reset yet.")
        }
        if now > certainBy + atResetNoticeLimit {
            return .suppress(code: "too_late", reason: "It reset more than 12 hours ago.")
        }
        return deliver(.resetHappened, window)
    }

    private static func evaluateAmount(_ rule: ReminderRule, _ window: UsageWindow, now: Date) -> DeliveryDecision {
        guard let percent = window.percentLeft else {
            return rule.remindWhenUnknown
                ? deliver(.checkUsage(left: nil), window)
                : .suppress(code: "remaining_unknown", reason: "The amount left isn't known.")
        }
        if percent == 0 { return .suppress(code: "exhausted", reason: "This limit is used up.") }
        if percent < rule.minRemainingPercent {
            return .suppress(
                code: "below_threshold",
                reason: "Only \(percent)% is left, less than the \(rule.minRemainingPercent)% you chose."
            )
        }
        if FreshnessPolicy.axis(of: window, now: now) == .current { return deliver(.allowance(left: percent), window) }
        return rule.evidencePolicy == .currentOnly
            ? .suppress(code: "evidence_too_old", reason: "The number may be out of date.")
            : deliver(.checkUsage(left: percent), window)
    }

    private static func deliver(_ intent: ReminderIntent, _ window: UsageWindow) -> DeliveryDecision {
        .deliver(.init(intent: intent, asOf: window.observedAt))
    }
}
