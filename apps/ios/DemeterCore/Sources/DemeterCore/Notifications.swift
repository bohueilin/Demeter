import Foundation

/// One local notification to have waiting.
public struct PendingNotification: Equatable, Identifiable, Sendable {
    /// Stable: the same reminder for the same reset always has the same id.
    public let id: String
    public let fireDate: Date
    public let title: String
    public let body: String
    public let accountId: String
}

public struct ReminderText: Equatable, Sendable {
    public let title: String
    public let body: String
}

extension DemeterData {

    /// Every reminder that should be waiting at `now`, soonest first. Replace the app's pending
    /// requests with this list whenever the data, the clock or the time zone changes.
    ///
    /// Each text is written for the moment it appears ("checked 3 days ago"). As nothing of the app
    /// runs when one fires, limits that repeat are planned for all the cycles Demeter may roll
    /// forward to, not just the next one.
    /// - Parameter limit: iOS keeps at most 64 waiting notifications and drops the rest.
    public func pendingNotifications(now: Date, zone: TimeZone = .current, limit: Int = 60) -> [PendingNotification] {
        let states = Dictionary(uniqueKeysWithValues: windowStates(zone: zone).map { ($0.window.id, $0) })
        let names = Dictionary(uniqueKeysWithValues: accounts.map { ($0.id, $0.nickname) })
        let found = rules.flatMap { rule -> [PendingNotification] in
            guard let state = states[rule.windowId], let name = names[rule.accountId] else { return [] }
            return Self.triggers(rule, state, now: now, zone: zone).compactMap { trigger in
                notification(for: trigger, rule, state, name: name, zone: zone)
            }
        }
        return Array(found.sorted { ($0.fireDate, $0.id) < ($1.fireDate, $1.id) }.prefix(limit))
    }

    private static func triggers(_ rule: ReminderRule, _ state: WindowState, now: Date, zone: TimeZone) -> [PlannedTrigger] {
        var triggers: [PlannedTrigger] = []
        var moment = now
        while true {
            triggers += ReminderPolicy.desiredTriggers(rule, state.window, state.cadence, now: moment, zone: zone)
            // On to the next cycle, until the limit no longer rolls forward.
            guard let reset = state.at(moment, zone: zone).resetCertainBy(zone: zone), reset > moment else { break }
            moment = reset
        }
        // Quiet hours can move several warnings to one moment, and they would all say the same:
        // the one closest to the reset stays. The at-reset notice says something else.
        var seen = Set<String>()
        return triggers.sorted { $0.leadMinutes < $1.leadMinutes }.filter {
            seen.insert($0.leadMinutes == ReminderRule.atReset ? $0.logicalId : "\($0.triggerAt.timeIntervalSince1970)").inserted
        }
    }

    private func notification(
        for trigger: PlannedTrigger, _ rule: ReminderRule, _ state: WindowState, name: String, zone: TimeZone
    ) -> PendingNotification? {
        let decision = ReminderPolicy.evaluate(
            rule, state.window, state.cadence,
            expectedResetAt: trigger.resetAt, leadMinutes: trigger.leadMinutes, now: trigger.triggerAt, zone: zone
        )
        guard case .deliver(let delivery) = decision else { return nil }
        let text = Words.reminder(
            name, state.window, delivery, resetAt: trigger.resetAt, state.cadence, now: trigger.triggerAt, zone: zone
        )
        return PendingNotification(
            id: trigger.logicalId, fireDate: trigger.triggerAt, title: text.title, body: text.body, accountId: rule.accountId
        )
    }

    /// Which of the notifications on show belong to a tool, or to one limit of it, so they can be
    /// cleared when it is removed. With `keep`, only those no newer than that one, and not it.
    public static func reminderIds(
        among active: [String], accountId: String, windowId: String? = nil, keep: String? = nil
    ) -> [String] {
        // "demeter:account:window:reset:lead"
        func reset(_ id: String) -> Int? {
            let parts = id.split(separator: ":")
            return parts.count > 3 ? Int(parts[3]) : nil
        }
        let prefix = "demeter:\(accountId):" + (windowId.map { "\($0):" } ?? "")
        let keepReset = keep.flatMap(reset)
        return active.filter { id in
            guard id.hasPrefix(prefix), id != keep else { return false }
            // A late notice for an earlier cycle never retires a later cycle's.
            guard let keepReset else { return true }
            return (reset(id) ?? .min) <= keepReset
        }
    }
}

extension Words {

    /// A reminder's title and text. A number always comes with its age, and is never made up.
    static func reminder(
        _ name: String, _ window: UsageWindow, _ delivery: DeliveryDecision.Delivery,
        resetAt: Date, _ cadence: ResetCadence, now: Date, zone: TimeZone
    ) -> ReminderText {
        let expires = Ranking.isFullReset(window)
        let resets = (expires ? "expires " : "resets ") + TimeFormat.untilReset(resetAt, timeShown: window.resetTimeShown, now: now, zone: zone)
        let ago = TimeFormat.agoPhrase(delivery.asOf, now: now, zone: zone)
        // Gemini's usage page doesn't show Antigravity's limit; only the Mac reads it.
        let onlyMacKnows = window.source == .mac && Ranking.isSideQuota(window)
        switch delivery.intent {
        case .allowance(let left):
            // The amount comes first: a collapsed notification cuts a long title off.
            return ReminderText(
                title: "\(name): \(left)% left · \(resets)",
                body: "\(window.label), checked \(ago). Use it before it \(expires ? "expires" : "resets")."
            )
        case .checkUsage(let left):
            // A number from before an earlier reset says nothing now.
            let body = if let left, window.resetAt == resetAt {
                "You had \(left)% left \(ago). " + (onlyMacKnows ? "Open Demeter to check for a newer number." : "Take a new screenshot to see what is left now.")
            } else if onlyMacKnows {
                "Open Demeter to check for a newer number."
            } else {
                "Take a screenshot of its usage page to see what is left."
            }
            return ReminderText(title: "\(name) (\(window.label)) \(resets)", body: body)
        case .resetHappened:
            // Only while the period it was read in still runs: quiet hours can hold this notice past that too.
            let body = if let left = window.percentLeft, let newReset = window.resetAt, newReset > resetAt,
                          !window.resetHasPassed(now: now, zone: zone) {
                "\(left)% left, checked \(ago)."
            } else if cadence.kind == .startsOnUse {
                "A new period starts when you next use it."
            } else if onlyMacKnows {
                "Open Demeter to check for a newer number."
            } else {
                "Take a screenshot of its usage page to see what you have now."
            }
            return ReminderText(title: "\(name) (\(window.label)) has \(expires ? "expired" : "reset")", body: body)
        }
    }

    /// What a reminder with this rule would say now, for the reminder page. The same code words the
    /// real one, so the page can't promise anything else.
    public static func reminderPreview(
        _ name: String, _ state: WindowState, _ rule: ReminderRule, now: Date, zone: TimeZone = .current
    ) -> ReminderText {
        let limit = state.at(now, zone: zone)
        guard let resetAt = limit.resetAt, let certainBy = limit.resetCertainBy(zone: zone) else {
            return ReminderText(title: "Nothing yet", body: "Demeter doesn't know when this limit resets.")
        }
        if rule.leadMinutes.isEmpty { return ReminderText(title: "No reminder", body: "Choose when, above.") }
        // With only "When it resets" chosen, show that notice, as it would arrive.
        let lead = rule.leadMinutes.filter { $0 > 0 }.min() ?? ReminderRule.atReset
        let decision = ReminderPolicy.evaluate(
            rule, state.window, state.cadence, expectedResetAt: resetAt, leadMinutes: lead,
            now: lead == ReminderRule.atReset ? max(now, certainBy) : now, zone: zone
        )
        switch decision {
        case .deliver(let delivery):
            return reminder(name, state.window, delivery, resetAt: resetAt, state.cadence, now: now, zone: zone)
        case .suppress(_, let reason):
            return ReminderText(title: "No reminder", body: reason)
        }
    }
}
