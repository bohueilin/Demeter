import DemeterCore
import Foundation
import WidgetKit

/// What the widget says from `date` on. Every time in it is a clock time or a date ("Resets Thu
/// 11:00 AM", "checked 9:14 AM"), never "in 3 hours", so it stays true until the next entry.
struct UsageEntry: TimelineEntry {
    let date: Date
    let content: Content

    struct Content: Equatable {
        /// "Use Claude next", or what to say when no tool stands out.
        let title: String
        /// Explains the title when no tool does.
        var line = ""
        /// Only then is anything red.
        var isSuggestion = false
        /// The tool the title is about.
        var main: ToolLine?
        /// The other tools, in the order to use them.
        var others: [ToolLine] = []
    }
}

/// One tool, in words that fit a widget.
struct ToolLine: Equatable, Identifiable {
    let id: String
    let provider: Provider
    let name: String
    /// Nil when nothing is known about now: then no old number, date or age is shown either.
    var percent: Int?
    /// "Resets Thu 11:00 AM"
    let reset: String
    /// "checked 9:14 AM"
    var age = ""

    /// "72% left"
    var amount: String? { percent.map { $0 == 0 ? "Used up" : "\($0)% left" } }

    /// Everything about the tool, for VoiceOver.
    var spoken: String { [name, amount, age, reset].compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: ", ") }

    init(_ account: MonitoredAccount, _ limits: [UsageWindow], now: Date) {
        id = account.id
        provider = account.provider
        name = account.nickname
        guard let lead = Ranking.lead(limits, now: now) else {
            reset = "No numbers yet"
            return
        }
        // Reset since, so nothing on record is true any more.
        if lead.projection != nil || lead.resetHasPassed(now: now) {
            reset = "Needs a new number"
            return
        }
        percent = lead.percentLeft
        age = "checked " + (Self.calendar.isDate(lead.observedAt, inSameDayAs: now)
            ? Self.format(lead.observedAt, "h:mm a") : Self.format(lead.observedAt, "MMM d"))
        reset = Self.resetText(lead, limits, now: now)
    }

    private static func resetText(_ lead: UsageWindow, _ limits: [UsageWindow], now: Date) -> String {
        if let waiting = Ranking.blockedBy(limits, now: now), !lead.isUsedUp {
            return "Paused until " + day(waiting.resetAt!, timeShown: waiting.resetTimeShown, now: now)
        }
        let said = Words.leadLine(lead, of: limits, now: now)
        guard let resetAt = lead.resetAt else { return said }
        let verb = lead.isUsedUp ? "Back " : Ranking.isFullReset(lead) ? "Expires " : "Resets "
        // Named, as on Today, when it only stands in for the tool's main limit.
        let label = said.hasPrefix(lead.label + " · ") ? lead.label + " · " : ""
        return label + verb + day(resetAt, timeShown: lead.resetTimeShown, now: now)
    }

    /// "Thu 11:00 AM", "Thu" when the page gave only a day, or "Nov 24" from a week ahead.
    private static func day(_ date: Date, timeShown: Bool, now: Date) -> String {
        let weekAhead = calendar.date(byAdding: .day, value: 7, to: calendar.startOfDay(for: now))!
        return format(date, date >= weekAhead ? "MMM d" : timeShown ? "EEE h:mm a" : "EEE")
    }

    /// The same English wording as the rest of Demeter, whatever the phone's language or calendar.
    private static func format(_ date: Date, _ pattern: String) -> String {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.calendar = calendar
        formatter.dateFormat = pattern
        return formatter.string(from: date)
    }

    static let calendar = Calendar(identifier: .gregorian)
}

extension UsageEntry.Content {
    static let unreadable = Self(title: "Couldn't read your numbers", line: "Open Demeter to see more.")

    init(_ data: DemeterData, now: Date) {
        if data.accounts.isEmpty {
            self.init(title: "Which AI tools do you use?", line: "Open Demeter to add them.")
            return
        }
        let limits = data.limits(now: now)
        let order = Ranking.byUrgency(data.accounts, limits, now: now)
        func line(_ account: MonitoredAccount) -> ToolLine { ToolLine(account, limits[account.id] ?? [], now: now) }

        if let next = Ranking.nextToUse(order, limits, now: now),
           let limit = Ranking.currentLead(limits[next.id] ?? [], now: now) {
            self.init(
                title: Words.nextTitle(next.nickname, limit, now: now), isSuggestion: true, main: line(next),
                others: order.filter { $0.id != next.id }.map(line)
            )
        } else {
            let calm = Words.nothingToRush(order, limits, now: now)
            // Its line may count down ("Claude, in 3h"), so the tool it names is shown instead. The
            // longest name wins: "Claude work" also contains "Claude".
            let named = order.filter { calm.title.contains($0.nickname) || calm.line.contains($0.nickname) }
                .max { $0.nickname.count < $1.nickname.count }
            self.init(
                title: calm.title, line: named == nil ? calm.line : "", main: named.map(line),
                others: order.filter { $0.id != named?.id }.map(line)
            )
        }
    }
}

struct UsageTimeline: TimelineProvider {
    func placeholder(in context: Context) -> UsageEntry { Self.example }

    func getSnapshot(in context: Context, completion: @escaping (UsageEntry) -> Void) {
        let data = try? SharedStore.store.read()
        // The widget gallery shows made-up tools, named "(sample)", until there are real ones.
        if context.isPreview, data?.accounts.isEmpty ?? true {
            completion(Self.example)
        } else {
            completion(UsageEntry(date: .now, content: data.map { .init($0, now: .now) } ?? .unreadable))
        }
    }

    func getTimeline(in context: Context, completion: @escaping (Timeline<UsageEntry>) -> Void) {
        let now = Date.now
        if let data = try? SharedStore.store.read() {
            completion(Timeline(entries: Self.entries(data, from: now), policy: .after(now + 24 * 3600)))
        } else {
            // It may only be that the phone was not unlocked yet since it started.
            completion(Timeline(entries: [UsageEntry(date: now, content: .unreadable)], policy: .after(now + 15 * 60)))
        }
    }

    /// One entry for each moment the words change. Resets and new days are known exactly; which tool
    /// comes first also shifts slowly as time passes, so the coming day is checked every hour. Later
    /// moments are there in case iOS is late to ask again: a number must not outlive its reset.
    static func entries(_ data: DemeterData, from now: Date) -> [UsageEntry] {
        let hours = (1...24).map { now + Double($0) * 3600 }
        let today = ToolLine.calendar.startOfDay(for: now)
        let midnights = (1...7).map { ToolLine.calendar.date(byAdding: .day, value: $0, to: today)! }
        let resets = data.limits(now: now).values.joined().compactMap { $0.resetCertainBy() }.filter { $0 > now }

        var entries = [UsageEntry(date: now, content: .init(data, now: now))]
        for moment in Set(hours + midnights + resets).sorted() {
            let content = UsageEntry.Content(data, now: moment)
            if content != entries.last?.content { entries.append(UsageEntry(date: moment, content: content)) }
        }
        return entries
    }

    static var example: UsageEntry {
        var data = DemeterData()
        data.addSamples()
        return UsageEntry(date: .now, content: .init(data, now: .now))
    }
}
