import Foundation

/// Which limit speaks for a tool, and which tool to use next. Today and the widget both use this.
/// Pass limits as they stand now (`DemeterData.limits(now:)`).
public enum Ranking {

    /// How the pages name a tool's main limit. "Fable only" or "Antigravity weekly" is another limit.
    static let mainName = Pattern(#"^(?:(?:weekly|monthly|5[\s-]?hours?) (?:usage )?limit|current (?:session|usage)|all models)$"#)

    /// The limit a tool leads with: the broad weekly one people plan around, not the 5-hour one
    /// that comes and goes.
    public static func headline(_ limits: [UsageWindow]) -> UsageWindow? {
        func rank(_ limit: UsageWindow) -> (Int, Int, TimeInterval, String) {
            let kind = switch limit.kind {
            case .weekly: 0
            case .monthly: 1
            case .credits: 2
            case .session: 3
            case .custom: 4
            }
            // "All models" first, then the tool's main limit, one model's limit, and a side quota.
            let name = isSideQuota(limit) ? 3 : limit.label.has("all") ? 0 : mainName.matches(limit.label) ? 1 : 2
            // Then the newest number.
            return (kind, name, -limit.observedAt.timeIntervalSince1970, limit.label)
        }
        return limits.min { rank($0) < rank($1) }
    }

    /// Antigravity is a side quota of a Gemini account.
    static func isSideQuota(_ limit: UsageWindow) -> Bool { limit.label.hasPrefix("Antigravity") }

    /// ChatGPT's "Full reset · Nov 6": an extra reset the person can use until it expires.
    public static func isFullReset(_ limit: UsageWindow) -> Bool { limit.label.hasPrefix("Full reset") }

    /// The limits worth showing: one whose reset has passed says nothing about now. One with no
    /// reset time stays, as its number holds.
    public static func upcoming(_ limits: [UsageWindow], now: Date, zone: TimeZone = .current) -> [UsageWindow] {
        limits.filter { !$0.resetHasPassed(now: now, zone: zone) }
    }

    /// Limits that have reset and need a new number. One-time ones ("Full reset · Nov 6") don't
    /// come back, so once passed they are simply gone.
    public static func awaitingReading(_ limits: [UsageWindow], now: Date, zone: TimeZone = .current) -> [UsageWindow] {
        limits.filter { $0.kind != .custom && $0.resetHasPassed(now: now, zone: zone) }
    }

    /// The upcoming limit a tool leads with. Nil when it needs a number first: nothing was read yet,
    /// or its limits have reset and only a one-time one is still ahead.
    public static func currentLead(_ limits: [UsageWindow], now: Date, zone: TimeZone = .current) -> UsageWindow? {
        guard let lead = headline(upcoming(limits, now: now, zone: zone)) else { return nil }
        return lead.kind == .custom && !awaitingReading(limits, now: now, zone: zone).isEmpty ? nil : lead
    }

    /// The limit a tool leads with; an expired one only when it has nothing current.
    public static func lead(_ limits: [UsageWindow], now: Date, zone: TimeZone = .current) -> UsageWindow? {
        currentLead(limits, now: now, zone: zone) ?? headline(limits)
    }

    /// The used-up 5-hour limit that keeps a tool from being used right now, whatever its weekly
    /// limit still holds. Its `resetAt` is never nil.
    public static func blockedBy(_ limits: [UsageWindow], now: Date, zone: TimeZone = .current) -> UsageWindow? {
        upcoming(limits, now: now, zone: zone)
            .filter { $0.kind == .session && $0.resetAt != nil && $0.isUsedUp && !isSideQuota($0) }
            .max { $0.resetAt! < $1.resetAt! }
    }

    /// Perplexity is tracked but never suggested, and always comes last.
    public static func isRanked(_ account: MonitoredAccount) -> Bool { account.provider != .perplexity }

    /// Tools in the order to use them: most left against the soonest reset first, then those waiting
    /// for a 5-hour limit, those with nothing to lose yet, used up, expired, never read, and
    /// unranked ones last. Ties keep their order.
    public static func byUrgency(
        _ accounts: [MonitoredAccount], _ limits: [String: [UsageWindow]], now: Date, zone: TimeZone = .current
    ) -> [MonitoredAccount] {
        accounts.enumerated().map { position, account in
            let own = limits[account.id] ?? []
            let lead = lead(own, now: now, zone: zone)
            let score = lead.map { DashboardPolicy.capacityAtRisk($0, now: now, zone: zone) } ?? 0
            let tier = tier(account, lead: lead, score: score, isBlocked: blockedBy(own, now: now, zone: zone) != nil, now: now, zone: zone)
            return (account: account, rank: (tier, -score, lead?.resetAt ?? .distantFuture, position))
        }.sorted { $0.rank < $1.rank }.map(\.account)
    }

    private static func tier(
        _ account: MonitoredAccount, lead: UsageWindow?, score: Double, isBlocked: Bool, now: Date, zone: TimeZone
    ) -> Int {
        guard isRanked(account) else { return 6 }
        guard let lead else { return 5 }
        if lead.resetHasPassed(now: now, zone: zone) { return 4 }
        if lead.isUsedUp { return 3 }
        if score <= 0 { return 2 }
        return isBlocked ? 1 : 0
    }

    /// The tool to use next, if one stands out: the one with the most to lose that is free to use.
    public static func nextToUse(
        _ order: [MonitoredAccount], _ limits: [String: [UsageWindow]], now: Date, zone: TimeZone = .current
    ) -> MonitoredAccount? {
        let free = order.filter { isRanked($0) && blockedBy(limits[$0.id] ?? [], now: now, zone: zone) == nil }
        let leads = free.compactMap { currentLead(limits[$0.id] ?? [], now: now, zone: zone) }
        let best = DashboardPolicy.suggestedNext(leads, now: now, zone: zone)
        return free.first { $0.id == best?.accountId }
    }
}
