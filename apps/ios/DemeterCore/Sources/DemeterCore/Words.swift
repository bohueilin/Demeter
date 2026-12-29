import Foundation

/// The sentences Demeter shows about a limit. Any new phrase shown beside a number must also be
/// one `ScreenClassifier` knows as Demeter's own.
public enum Words {

    public static let needsNumber = "Has reset. Needs a new number."

    /// The line about a limit's reset, for a limit `Ranking.upcoming` keeps.
    public static func resetLine(_ limit: UsageWindow, now: Date, zone: TimeZone = .current) -> String {
        guard let resetAt = limit.resetAt else {
            return Ranking.isSideQuota(limit) ? "Starts when you first use it" : "No reset time yet"
        }
        // Rolled forward from the last reset seen: the new cycle's number is still to come.
        if limit.projection != nil { return needsNumber }
        let at = TimeFormat.untilReset(resetAt, timeShown: limit.resetTimeShown, now: now, zone: zone)
        if limit.isUsedUp { return "Used up. Back \(at)" }
        return Ranking.isFullReset(limit) ? "Expires \(at)" : "Resets \(at)"
    }

    /// `resetLine` for the limit a tool leads with, naming it when it only stands in for the tool's
    /// main limit, which has reset.
    public static func leadLine(_ lead: UsageWindow, of limits: [UsageWindow], now: Date, zone: TimeZone = .current) -> String {
        let standsIn = Ranking.isSideQuota(lead) || lead.id != Ranking.headline(limits)?.id
        return (standsIn ? "\(lead.label) · " : "") + resetLine(lead, now: now, zone: zone)
    }

    /// The one line under a tool's name in the list: what it waits for, or when it resets.
    public static func toolLine(_ limits: [UsageWindow], now: Date, zone: TimeZone = .current) -> String {
        if limits.isEmpty { return "No numbers yet" }
        guard let lead = Ranking.currentLead(limits, now: now, zone: zone) else { return needsNumber }
        if !lead.isUsedUp, let wait = Ranking.blockedBy(limits, now: now, zone: zone) {
            return "\(wait.label) · \(resetLine(wait, now: now, zone: zone))"
        }
        return leadLine(lead, of: limits, now: now, zone: zone)
    }

    /// One limit as a picture or pasted text gave it: "72% left, resets Sat, in 2 days".
    public static func asRead(_ limit: ParsedWindow, now: Date, zone: TimeZone = .current) -> String {
        let amount = limit.exhausted ? "used up" : limit.remainingPercent.map { "\($0)% left" } ?? "amount not shown"
        guard let reset = limit.reset else { return "\(amount), no reset time" }
        return "\(amount), resets \(TimeFormat.untilReset(reset.at, timeShown: reset.timeShown, now: now, zone: zone))"
    }

    /// An old number overstates what is left: usage only grows until the reset.
    public static func isOld(_ limit: UsageWindow, now: Date) -> Bool {
        FreshnessPolicy.axis(of: limit, now: now) == .stale
    }

    /// The title for the tool to use next. An old number can name the wrong tool, so it asks for a look first.
    public static func nextTitle(_ name: String, _ limit: UsageWindow, now: Date) -> String {
        FreshnessPolicy.axis(of: limit, now: now) == .current ? "Use \(name) next" : "Check \(name) first"
    }

    /// "That's about 36% a day until then."; nil under a day, or with nothing to use up.
    public static func paceLine(_ limit: UsageWindow, now: Date, zone: TimeZone = .current) -> String? {
        DashboardPolicy.percentPerDay(limit, now: now, zone: zone).map { "That's about \($0)% a day until then." }
    }

    /// What an import saved, always dated: a later screenshot of it must not pass for a new reading.
    public static func imported(_ summary: String, readAt: Date, now: Date, zone: TimeZone = .current) -> String {
        "Checked \(TimeFormat.agoPhrase(readAt, now: now, zone: zone)): \(summary)"
    }

    /// What to say when `Ranking.nextToUse` finds nothing: a title and one line.
    public static func nothingToRush(
        _ order: [MonitoredAccount], _ limits: [String: [UsageWindow]], now: Date, zone: TimeZone = .current
    ) -> (title: String, line: String) {
        // What is known of a tool since its last reset: its main limit, or the 5-hour one it waits for.
        func knownLimit(_ tool: MonitoredAccount) -> UsageWindow? {
            let own = limits[tool.id] ?? []
            if let lead = Ranking.currentLead(own, now: now, zone: zone), lead.projection == nil { return lead }
            return Ranking.blockedBy(own, now: now, zone: zone)
        }
        let ranked = order.filter(Ranking.isRanked)
        let tools = ranked.isEmpty ? order : ranked
        // A tool that is not in here may well be free to use.
        let known = tools.compactMap { tool in knownLimit(tool).map { (tool: tool, limit: $0) } }
        // Perplexity alone is never suggested, so that isn't promised.
        let then = ranked.isEmpty ? "Then Demeter can show what's left and when it resets." : "Then Demeter can tell you which tool to use next."
        if known.isEmpty { return ("Add your numbers", then) }

        func soonest(_ limits: [(tool: MonitoredAccount, limit: UsageWindow)]) -> (name: String, reset: String)? {
            guard let first = limits.filter({ $0.limit.resetAt != nil }).min(by: { $0.limit.resetAt! < $1.limit.resetAt! })
            else { return nil }
            let shown = first.limit.resetTimeShown
            return (first.tool.nickname, TimeFormat.untilReset(first.limit.resetAt!, timeShown: shown, now: now, zone: zone))
        }
        // What keeps each of them from being used now: its used-up main limit, or its 5-hour one.
        let waiting = known.compactMap { tool, lead in
            (lead.isUsedUp ? lead : Ranking.blockedBy(limits[tool.id] ?? [], now: now, zone: zone)).map { (tool: tool, limit: $0) }
        }
        if waiting.count < known.count {
            guard let next = soonest(known) else { return ("Add a reset time", then) }
            // Only Perplexity: Demeter never suggests it, however much would be lost.
            if ranked.isEmpty { return ("Next reset: \(next.name)", "It resets \(next.reset).") }
            return ("Nothing to rush", "Next reset: \(next.name), \(next.reset).")
        }
        // A tool that only waits for its 5-hour limit still has some left, and so may Perplexity.
        let someLeft = order.contains { knownLimit($0).map { !$0.isUsedUp } ?? false }
        if let other = tools.first(where: { tool in !known.contains { $0.tool.id == tool.id } })?.nickname {
            let why = someLeft ? "There is nothing else to suggest." : "Every tool with a number is used up."
            return ("Try \(other)", "\(why) Add \(other)'s number to see what's left.")
        }
        let title = someLeft ? "Nothing to suggest" : "Everything is used up"
        guard let next = soonest(waiting) else { return (title, "Demeter doesn't know yet when the next tool comes back.") }
        return (title, "\(next.name) is back first: \(next.reset).")
    }
}
