import Foundation

/// The Mac the person paired, and what came of its last file.
public struct PairedMac: Codable, Equatable, Sendable {
    public let name: String
    let bridgeId: String
    let publicKey: Data
    let keyId: String
    let pairedAt: Date
    var lastSeq = 0
    /// When the Mac wrote the last file Demeter used.
    var lastFileAt: Date?
    /// Why the latest file wasn't used; nil when it was.
    public internal(set) var refusal: String?
    /// What each of the Mac's tools said last time.
    public internal(set) var tools: [Tool] = []
    var links: [Link] = []

    public struct Tool: Codable, Equatable, Identifiable, Sendable {
        public let id: String
        /// When the Mac read its numbers; nil when it got none.
        public let readAt: Date?
        /// What the Mac says about it, if anything.
        public let detail: String?

        public var name: String {
            switch id {
            case "codex": "ChatGPT (Codex)"
            case "claude": "Claude"
            case "antigravity": "Gemini (Antigravity)"
            default: id
            }
        }
    }

    /// Which limit here one of the Mac's limits updates. Kept after the person removes that limit or
    /// its tool, so that neither comes back.
    struct Link: Codable, Equatable, Sendable {
        let source: MacSource
        let accountId: String
        let limitId: String
    }

    /// When the Mac last sent something, or was paired.
    public var lastHeardAt: Date { lastFileAt ?? pairedAt }

    /// "No new numbers from your Mac since Friday."; nil for the first 24 hours, as a Mac may well sleep.
    public func silence(now: Date, zone: TimeZone = .current) -> String? {
        let last = lastHeardAt
        guard now.timeIntervalSince(last) >= .day else { return nil }
        return "No new numbers from your Mac since \(zone.format(last, zone.days(from: last, to: now) < 7 ? "EEEE" : "MMM d"))."
    }
}

/// What came of reading the Mac's file.
public enum MacReading: Equatable, Sendable {
    case updated
    case nothingNew
    /// From a Mac that isn't paired: the person compares its code first.
    case newMac(MacPairing)
    case refused(String)

    public var message: String {
        switch self {
        case .updated: "Updated from your Mac."
        case .nothingNew: "Nothing new from your Mac yet."
        case .newMac: "Compare your Mac's code first: open Settings, then Automatic updates."
        case .refused(let why): "The last file from your Mac wasn't used. \(why)"
        }
    }
}

extension DemeterData {

    /// The person saw the same code on both. Limits stay where they are when the Mac was only set up
    /// again, or replaced; a new key starts its own count of files.
    public mutating func pairMac(_ pairing: MacPairing, now: Date = Date()) {
        mac = PairedMac(
            name: pairing.name, bridgeId: pairing.bridgeId, publicKey: pairing.publicKey, keyId: pairing.keyId,
            pairedAt: now.wholeSeconds, links: mac?.links ?? []
        )
        log("Automatic updates are on, from \(pairing.name).", now: now)
    }

    public mutating func forgetMac(now: Date = Date()) {
        if mac == nil { return }
        mac = nil
        log("Automatic updates are off. Your limits keep their last numbers.", now: now)
    }

    /// Saves what is new in the Mac's file. A file that can't be used changes no number.
    public mutating func readMacFile(_ json: Data, now: Date = Date(), zone: TimeZone = .current) -> MacReading {
        do throws(MacFile.Problem) {
            let file = try MacFile(json)
            if file.keyId != mac?.keyId, let pairing = file.pairing { return .newMac(pairing) }
            guard let mac else { throw .noPairing }
            let contents = try file.open(from: mac, now: now)
            let isUpdated = save(contents, now: now, zone: zone)
            return isUpdated ? .updated : .nothingNew
        } catch .alreadyRead {
            mac?.refusal = nil
            return .nothingNew
        } catch {
            let why = error.message
            // The same file is read many times, and noted once.
            if let mac, mac.refusal != why { log("A file from your Mac wasn't used: \(why)", now: now) }
            mac?.refusal = why
            return .refused(why)
        }
    }

    /// True when a number was saved.
    private mutating func save(_ contents: MacFile.Contents, now: Date, zone: TimeZone) -> Bool {
        var saved: [String: [String]] = [:]
        // A file from the future shows how far the Mac's clock runs ahead. Not corrected, an old reading
        // sent again would beat a newer one made here.
        let ahead = max(0, contents.issuedAt.timeIntervalSince(now))
        for window in contents.windows {
            // Read after its own reset: the number is from a cycle that is over.
            if let reset = window.resetsAt, reset <= min(window.observedAt, now) { continue }
            let isAmbiguous = contents.windows.contains {
                $0.source != window.source && $0.provider == window.provider && $0.source.kind == window.source.kind
            }
            if let limit = save(window, readAt: min(window.observedAt - ahead, now), isAmbiguous: isAmbiguous, now: now, zone: zone) {
                saved[limit.accountId, default: []].append(Self.summary(of: limit))
            }
        }
        for account in accounts {
            guard let limits = saved[account.id] else { continue }
            log("Updated from your Mac: \(limits.joined(separator: " · ")).", accountId: account.id, now: now)
        }
        mac?.lastSeq = contents.seq
        // A Mac's clock may run ahead, which must not hide that it stopped sending.
        mac?.lastFileAt = min(contents.issuedAt, now).wholeSeconds
        mac?.refusal = nil
        mac?.tools = contents.collectors.filter { $0.id != "codex-rollout" }.map { tool in // Codex again, by another way
            let read = contents.windows.filter { $0.source.tool == tool.id }.map(\.observedAt).max()
            return .init(id: tool.id, readAt: read.map { min($0 - ahead, now) }, detail: tool.detail ?? (read == nil ? "No numbers this time." : nil))
        }
        return !saved.isEmpty
    }

    /// The limit as saved; nil when Demeter already has this number or a newer one.
    private mutating func save(_ window: MacFile.Window, readAt: Date, isAmbiguous: Bool, now: Date, zone: TimeZone) -> UsageWindow? {
        guard let link = link(for: window, isAmbiguous: isAmbiguous, now: now) else { return nil }
        let latest = latestReadings.first { $0.window.id == link.limitId }?.window
        let left = window.usedPercent.map { Int((100 - $0).rounded()) }
        let limit = UsageWindow(
            id: link.limitId, accountId: link.accountId, label: latest?.label ?? window.source.label, kind: window.source.kind,
            capacity: window.usedPercent == 100 ? .exhausted : left.map { .known(remainingPercent: $0) } ?? .unknown,
            resetAt: window.resetsAt, windowDuration: window.source.minutes.map { TimeInterval($0) * .minute },
            observedAt: readAt, source: .mac, confirmation: .unreviewed
        )
        if let latest {
            let isSame = latest.capacity == limit.capacity && latest.resetAt == limit.resetAt
            // The same number again only makes it a little younger.
            if limit.observedAt < latest.observedAt + (isSame ? 30 * .minute : 0) { return nil }
        }
        let replaced = readings.last { $0.window.id == limit.id }
        addReading(limit, now: now, zone: zone)
        // Several come every day. Only the last one before each reset is kept, or the file grows for ever.
        if let replaced, replaced.window.source == .mac, Self.isSameReset(replaced.window.resetAt, limit.resetAt) {
            readings.removeAll { $0.rowId == replaced.rowId }
        }
        return limit
    }

    private static func isSameReset(_ a: Date?, _ b: Date?) -> Bool {
        guard let a, let b else { return a == b }
        return abs(a.timeIntervalSince(b)) <= resetTolerance
    }

    /// Where one of the Mac's limits goes; nil when the person removed that limit or its tool.
    private mutating func link(for window: MacFile.Window, isAmbiguous: Bool, now: Date) -> PairedMac.Link? {
        let source = window.source
        let links = mac?.links ?? []
        if let link = links.first(where: { $0.source.key == source.key }), account(link.accountId) != nil {
            return latestReadings.contains { $0.window.id == link.limitId } ? link : nil
        }
        let own = accounts.filter { $0.provider == window.provider }
        let real = own.filter { !$0.isSample }
        let accountId: String
        if let account = real.first ?? own.first {
            accountId = account.id
        } else {
            guard !links.contains(where: { $0.source.provider == source.provider }),
                  let added = addAccount(window.provider, name: window.provider.displayLabel, now: now) else { return nil }
            accountId = added
        }
        // With two accounts of a tool, or after its linked one is gone, nothing says whose number this is.
        let isUnsure = real.count > 1 || links.contains { $0.source.key == source.key }
        let limit = isUnsure ? nil : existingLimit(for: source, in: accountId, isAmbiguous: isAmbiguous, takenBy: links)
        let link = PairedMac.Link(source: source, accountId: accountId, limitId: limit?.id ?? UUID().uuidString)
        mac?.links.removeAll { $0.source.key == source.key }
        mac?.links.append(link)
        return link
    }

    /// The limit the person already has for it: the one with its name, or their only one of its length.
    /// Nil whenever another could be meant: then it gets a limit of its own.
    private func existingLimit(for source: MacSource, in accountId: String, isAmbiguous: Bool, takenBy others: [PairedMac.Link]) -> UsageWindow? {
        func ifFree(_ limit: UsageWindow) -> UsageWindow? { others.contains { $0.limitId == limit.id } ? nil : limit }
        let sameLength = latestReadings.filter { !$0.isSample && $0.window.accountId == accountId && $0.window.kind == source.kind }.map(\.window)
        let named = sameLength.filter { limit in source.ownName.map(limit.label.has) ?? false }
        if named.count == 1, let limit = ifFree(named[0]) { return limit }
        // Antigravity's limit is not the Gemini app's, and "custom" is every unusual length.
        if source.tool == "antigravity" || source.kind == .custom || isAmbiguous || sameLength.count != 1 { return nil }
        return ifFree(sameLength[0])
    }

    /// A page's own name for a limit the Mac named: "Fable only" is "Claude weekly (fable)", and "Weekly
    /// usage limit" is "Codex weekly". Without this a screenshot would start the limit a second time.
    func limitFromMac(_ parsed: ParsedWindow, on page: [ParsedWindow], among existing: [UsageWindow]) -> UsageWindow? {
        let isMain = Ranking.mainName.matches(parsed.label)
            && page.filter { $0.kind == parsed.kind && Ranking.mainName.matches($0.label) }.count == 1
        let found = existing.filter { limit in
            limit.kind == parsed.kind && (mac?.links ?? []).contains { link in
                link.limitId == limit.id && (link.source.ownName.map(parsed.label.has) ?? isMain)
            }
        }
        return found.count == 1 ? found[0] : nil
    }
}
