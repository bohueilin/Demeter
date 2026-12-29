import Foundation

public enum TimeFormat {

    private static let dateTime = "MMM d, yyyy h:mm a"
    private static let dateOnly = "MMM d, yyyy"

    /// "Jul 21, 2026 3:50 PM", or the date alone at exactly midnight.
    public static func resetLabel(_ target: Date, zone: TimeZone = .current) -> String {
        zone.format(target, zone.minuteOfDay(target) == 0 ? dateOnly : dateTime)
    }

    /// A reset as the page stated it: "Oct 31, 2026 · time not shown" when it gave only a day.
    public static func parsedResetLabel(_ target: Date, timeShown: Bool, zone: TimeZone = .current) -> String {
        timeShown ? resetLabel(target, zone: zone) : zone.format(target, dateOnly) + " · time not shown"
    }

    /// When a limit resets, as a person would say it: "in 45 min", "in 9h 20m", "tomorrow, 1:31 PM",
    /// "Tue, in 5 days", "Jan 6, in 13 days". Days are calendar days, so the count matches the
    /// weekday beside it. A reset known only by its day is "today" or "tomorrow", never a clock time.
    public static func untilReset(_ resetAt: Date, timeShown: Bool, now: Date, zone: TimeZone = .current) -> String {
        if timeShown && resetAt.timeIntervalSince(now) < .day { return untilPhrase(resetAt, now: now) }
        let days = zone.days(from: now, to: resetAt)
        return switch days {
        case ..<0: "already passed"
        case 0: "today"
        case 1: timeShown ? "tomorrow, " + zone.format(resetAt, "h:mm a") : "tomorrow"
        case ..<7: "\(zone.format(resetAt, "EEE")), in \(days) days"
        default: "\(zone.format(resetAt, "MMM d")), in \(days) days"
        }
    }

    public static func untilPhrase(_ target: Date, now: Date) -> String {
        target < now ? "already passed" : "in " + span(target.timeIntervalSince(now))
    }

    /// "just now", "25 min ago", "3h 5m ago", "yesterday", "6 days ago".
    public static func agoPhrase(_ past: Date, now: Date, zone: TimeZone = .current) -> String {
        let age = now.timeIntervalSince(past)
        if age < .minute { return "just now" }
        if age < .day { return span(age) + " ago" }
        let days = zone.days(from: past, to: now)
        return days <= 1 ? "yesterday" : "\(days) days ago"
    }

    /// "45 min", "9h 20m", "1 day 3h", "5 days".
    public static func span(_ duration: TimeInterval) -> String {
        let allMinutes = Int(duration / .minute)
        let (days, hours, minutes) = (allMinutes / (24 * 60), allMinutes / 60 % 24, allMinutes % 60)
        if days >= 2 { return "\(days) days" }
        if days == 1 { return hours > 0 ? "1 day \(hours)h" : "1 day" }
        if hours >= 1 { return minutes > 0 ? "\(hours)h \(minutes)m" : "\(hours)h" }
        return "\(max(1, minutes)) min"
    }

    /// "3 days, 1 day before · when it resets": warnings first, the reset notice last.
    public static func leadsDescription(_ leads: [Int]) -> String {
        let warnings = leads.filter { $0 > 0 }.sorted(by: >).map(leadPhrase).joined(separator: ", ")
        let parts = [warnings.isEmpty ? nil : warnings + " before", leads.contains(0) ? "when it resets" : nil]
        return parts.compactMap { $0 }.joined(separator: " · ")
    }

    /// "3 days", "1 day", "4 hours", "90 minutes".
    public static func leadPhrase(_ minutes: Int) -> String {
        func count(_ n: Int, _ unit: String) -> String { "\(n) \(unit)\(n == 1 ? "" : "s")" }
        if minutes % (24 * 60) == 0 { return count(minutes / (24 * 60), "day") }
        if minutes % 60 == 0 { return count(minutes / 60, "hour") }
        return count(minutes, "minute")
    }

    /// "3 days before", or "When it resets".
    public static func leadChipLabel(_ lead: Int) -> String {
        lead == ReminderRule.atReset ? "When it resets" : leadPhrase(lead) + " before"
    }
}
