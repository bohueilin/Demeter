import Foundation

/// Everything Demeter keeps, as saved in its one file. Change it only inside `DemeterStore.update`.
///
/// Readings are only ever added: the latest one of a limit is what it shows, removing a limit adds a
/// reading marked deleted, and Undo adds the earlier one again. Pictures and their text are never kept.
public struct DemeterData: Codable, Equatable, Sendable {

    static let currentVersion = 1
    public static let maxAccountsPerProvider = 3

    private(set) var version = currentVersion
    /// The person's tools, oldest first. `Ranking.byUrgency` gives the order to show.
    public internal(set) var accounts: [MonitoredAccount] = []
    public internal(set) var rules: [ReminderRule] = []
    /// Pictures Demeter wasn't sure about, waiting for a look.
    public internal(set) var pending: [PendingImport] = []
    /// What Demeter did and why, oldest first.
    public internal(set) var history: [HistoryEvent] = []
    /// Whether each new weekly or monthly limit gets reminders by itself.
    public var autoReminders = true
    /// Set while automatic updates are on. Optional, as a file saved before them has none.
    public internal(set) var mac: PairedMac?
    var readings: [Reading] = []
    var imports: [ImportRecord] = []

    public init() {}
}

/// One reading of one limit.
struct Reading: Codable, Equatable, Sendable {
    /// Grows with every reading added.
    var rowId = 0
    var window: UsageWindow
    /// Made-up numbers of an example, never the person's own.
    var isSample = false
    var deleted = false
    /// How far ahead of GMT the clock was where a reset known only by its day was saved.
    var dayOffset: Int?

    /// The limit as it reads in `zone`: "Dec 31" stays December 31 when the person travels.
    func window(in zone: TimeZone) -> UsageWindow {
        guard let dayOffset, let resetAt = window.resetAt else { return window }
        var local = window
        local.resetAt = zone.sameDay(as: resetAt, offset: dayOffset)
        return local
    }
}

/// What one picture or pasted text saved, so Undo can take it back.
public struct ImportRecord: Codable, Equatable, Identifiable, Sendable {
    public let id: String
    public let createdAt: Date
    public let accountId: String
    /// "Weekly limit 72% left · 5-hour limit used up"
    public let summary: String
    var rowIds: [Int]
    var undone = false
}

/// The numbers of a picture Demeter won't save without asking.
public struct PendingImport: Codable, Equatable, Identifiable, Sendable {
    public let id: String
    /// The best guess; nil when the picture didn't say.
    public let provider: Provider?
    /// When the numbers were true, or when the picture was added if `isDateKnown` is false.
    public let readAt: Date
    public let isDateKnown: Bool
    public internal(set) var windows: [ParsedWindow]
    /// Why it needs a person, in plain words.
    public let reason: String
}

public struct HistoryEvent: Codable, Equatable, Identifiable, Sendable {
    public let id: Int
    public let at: Date
    /// Nil when it is about Demeter as a whole.
    public let accountId: String?
    public let message: String
}

// MARK: Reading

extension DemeterData {

    public func account(_ id: String) -> MonitoredAccount? { accounts.first { $0.id == id } }

    public func rule(forWindow id: String) -> ReminderRule? { rules.first { $0.windowId == id } }

    /// Each limit's latest reading and how its reset repeats.
    public func windowStates(zone: TimeZone = .current) -> [WindowState] {
        let undone = Set(imports.filter(\.undone).flatMap(\.rowIds))
        // Readings an Undo took back say nothing about when a limit resets.
        let trusted = readings.filter { !$0.deleted && !undone.contains($0.rowId) }
            .sorted { ($0.window.observedAt, $0.rowId) < ($1.window.observedAt, $1.rowId) }
        let resets = Dictionary(grouping: trusted, by: \.window.id).mapValues { $0.compactMap { $0.window(in: zone).resetAt } }
        return latestReadings.map { reading in
            let window = reading.window(in: zone)
            let cadence = account(window.accountId).map {
                CadencePolicy.cadence(for: $0.provider, window, observedResets: resets[window.id] ?? [], zone: zone)
            }
            return WindowState(window: window, cadence: cadence ?? .unknown)
        }
    }

    /// Every limit as it stands at `now`, by account id: what Today and the widget show.
    public func limits(now: Date, zone: TimeZone = .current) -> [String: [UsageWindow]] {
        Dictionary(grouping: windowStates(zone: zone).map { $0.at(now, zone: zone) }, by: \.accountId)
    }

    /// The latest reading of every limit that was not removed.
    var latestReadings: [Reading] {
        Dictionary(grouping: readings, by: \.window.id).values.compactMap(\.last)
            .filter { !$0.deleted }.sorted { $0.window.id < $1.window.id }
    }
}

// MARK: Tools

extension DemeterData {

    public func canAddAccount(_ provider: Provider) -> Bool {
        accounts.filter { $0.provider == provider }.count < Self.maxAccountsPerProvider
    }

    /// Adds each tool under its own name and returns the new ids. Real tools replace any examples.
    @discardableResult
    public mutating func addTools(_ tools: [Provider], now: Date = Date()) -> [String] {
        removeSamples(now: now)
        return tools.compactMap { addAccount($0, name: $0.displayLabel, now: now) }
    }

    /// Nil when there are already `maxAccountsPerProvider` of this tool.
    @discardableResult
    public mutating func addAccount(_ provider: Provider, name: String, now: Date = Date()) -> String? {
        guard canAddAccount(provider) else { return nil }
        let account = MonitoredAccount(provider: provider, nickname: name.trimmed, createdAt: now.wholeSeconds)
        accounts.append(account)
        return account.id
    }

    /// The caller makes sure the name isn't blank.
    public mutating func renameAccount(_ id: String, to name: String) {
        guard let i = accounts.firstIndex(where: { $0.id == id }) else { return }
        accounts[i].nickname = name.trimmed
    }

    /// Removes a tool with its numbers, reminders and history.
    public mutating func deleteAccount(_ id: String, now: Date = Date()) {
        accounts.removeAll { $0.id == id }
        readings.removeAll { $0.window.accountId == id }
        rules.removeAll { $0.accountId == id }
        imports.removeAll { $0.accountId == id }
        history.removeAll { $0.accountId == id }
        log("You removed a tool and its history.", now: now)
    }

    public mutating func deleteAll(now: Date = Date()) {
        self = DemeterData()
        log("You deleted all data.", now: now)
    }

    public mutating func log(_ message: String, accountId: String? = nil, now: Date = Date()) {
        history.append(HistoryEvent(id: (history.last?.id ?? 0) + 1, at: now.wholeSeconds, accountId: accountId, message: message))
        // The whole file is read by a widget with little memory, and no page shows more than this.
        if history.count > 500 { history.removeFirst(history.count - 500) }
    }
}

// MARK: Limits

extension DemeterData {

    /// Saves a new reading of a limit: one with a known `id` updates that limit, any other id starts
    /// a new one. The first real number saved to an example makes it the person's own.
    public mutating func record(_ window: UsageWindow, now: Date = Date(), zone: TimeZone = .current) {
        let words = switch window.source {
        case .manual: "You typed in \(window.label)."
        case .paste: "\(window.label) updated from text you pasted."
        case .screenshot: "\(window.label) updated from a screenshot."
        case .mac: "\(window.label) updated from your Mac."
        }
        log(words, accountId: window.accountId, now: now)
        addReading(window, now: now, zone: zone)
    }

    /// Returns the new reading's row id.
    @discardableResult
    mutating func addReading(_ window: UsageWindow, now: Date, zone: TimeZone) -> Int {
        let previous = windowStates(zone: zone).first { $0.window.id == window.id }
        let isFirst = !readings.contains { $0.window.id == window.id }
        var saved = window
        saved.observedAt = window.observedAt.wholeSeconds
        saved.resetAt = window.resetAt?.wholeSeconds
        saved.windowDuration = window.effectiveDuration
        saved.projection = nil
        let dayOffset = saved.resetTimeShown ? nil : saved.resetAt.map { zone.secondsFromGMT(for: $0) }
        let rowId = append(Reading(window: saved, dayOffset: dayOffset))

        if isFirst { addAutomaticReminder(saved, now: now) }
        if let previous { logMovedReset(from: previous, to: saved, now: now, zone: zone) }
        adoptSample(saved, now: now)
        return rowId
    }

    mutating func append(_ reading: Reading) -> Int {
        var added = reading
        added.rowId = (readings.last?.rowId ?? 0) + 1
        readings.append(added)
        return added.rowId
    }

    private mutating func addAutomaticReminder(_ window: UsageWindow, now: Date) {
        guard autoReminders, rule(forWindow: window.id) == nil,
              let rule = ReminderRule.automatic(accountId: window.accountId, windowId: window.id, kind: window.kind) else { return }
        saveRule(rule, now: now)
        log("Demeter set reminders for \(window.label) by itself. Change them any time.", accountId: window.accountId, now: now)
    }

    /// A fixed weekly reset that moved is worth saying: the countdown just changed.
    private mutating func logMovedReset(from previous: WindowState, to window: UsageWindow, now: Date, zone: TimeZone) {
        guard let before = previous.window.resetAt, let after = window.resetAt else { return }
        let dateOnly = !previous.window.resetTimeShown && !window.resetTimeShown
        guard let shift = CyclePolicy.anchorShift(from: before, previous.cadence, to: after, dateOnly: dateOnly, zone: zone)
        else { return }
        log(
            "\(window.label) now resets \(TimeFormat.span(abs(shift))) \(shift < 0 ? "earlier" : "later") than before.",
            accountId: window.accountId, now: now
        )
    }

    public mutating func deleteWindow(_ id: String, now: Date = Date()) {
        guard let latest = latestReadings.first(where: { $0.window.id == id }) else { return }
        remove(latest, now: now)
        log("\(latest.window.label) removed.", accountId: latest.window.accountId, now: now)
    }

    mutating func remove(_ latest: Reading, now: Date) {
        var removed = latest
        removed.deleted = true
        removed.window.observedAt = now.wholeSeconds
        _ = append(removed)
    }
}

// MARK: Reminders

extension DemeterData {

    /// Replaces the rule of the same limit, if it has one.
    public mutating func saveRule(_ rule: ReminderRule, now: Date = Date()) {
        rules.removeAll { $0.windowId == rule.windowId }
        rules.append(rule)
        let message = rule.enabled ? "Reminders set: \(TimeFormat.leadsDescription(rule.leadMinutes))." : "Reminders turned off."
        log(message, accountId: rule.accountId, now: now)
    }

    /// Turns one reminder time of a limit on or off, and leaves its other settings alone.
    public mutating func toggleLead(_ lead: Int, for window: UsageWindow, now: Date = Date()) {
        var rule = rule(forWindow: window.id) ?? ReminderRule(accountId: window.accountId, windowId: window.id, leadMinutes: [])
        var leads = Set(rule.leadMinutes)
        if rule.enabled && leads.contains(lead) { leads.remove(lead) } else { leads.insert(lead) }
        rule.leadMinutes = leads.sorted(by: >)
        rule.enabled = !leads.isEmpty
        saveRule(rule, now: now)
    }
}
