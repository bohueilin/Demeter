import Foundation

/// The text of one picture the person gave Demeter.
public struct Picture: Sendable {
    public let lines: [OcrLine]
    /// Nil when nothing says when it was taken: then Demeter asks before saving.
    public let capture: ScreenImporter.Capture?
    let isUnreadable: Bool

    /// Stands for a picture that couldn't be opened or read, so it is still counted.
    public static let unreadable = Picture(lines: [], capture: nil, isUnreadable: true)

    public init(lines: [OcrLine], capture: ScreenImporter.Capture?) {
        self.init(lines: lines, capture: capture, isUnreadable: false)
    }

    private init(lines: [OcrLine], capture: ScreenImporter.Capture?, isUnreadable: Bool) {
        self.lines = lines
        self.capture = capture
        self.isUnreadable = isUnreadable
    }
}

/// What became of the pictures.
public struct PicturesOutcome: Equatable, Sendable {
    public struct Saved: Equatable, Sendable {
        public let importId: String
        public let accountId: String
        public let name: String
        /// The tool was added for this picture.
        public let isNew: Bool

        public init(importId: String, accountId: String, name: String, isNew: Bool) {
            self.importId = importId
            self.accountId = accountId
            self.name = name
            self.isNew = isNew
        }
    }

    /// What Undo takes back.
    public var saved: [Saved] = []
    /// How many now wait in `DemeterData.pending`.
    public var needReview = 0
    public var alreadyKnown = 0
    /// Usage pages so old that every limit on them has reset since.
    public var tooOld = 0
    public var notUsage = 0
    /// Pictures that couldn't be opened or read. Trying again may help.
    public var unreadable = 0

    /// What to tell the person; nil when the page about pictures that need a look says it all.
    public var message: String? {
        let unused = tooOld + notUsage
        var rest = unused == 0 ? nil : "\(unused) other picture\(unused == 1 ? "" : "s") couldn't be used."
        let main: String?
        if !saved.isEmpty {
            main = names + (saved.allSatisfy(\.isNew) ? " added." : " updated.")
        } else if needReview > 0 {
            main = nil
        } else if alreadyKnown > 0 {
            main = "Demeter already had these numbers."
        } else if unused > 1 {
            main = "These pictures couldn't be used. Each should show a percentage and a reset date that is still to come."
            rest = nil
        } else if tooOld > 0 {
            main = "This picture is too old. Its limits have reset since, so take a new one."
            rest = nil
        } else if notUsage > 0 {
            main = "This doesn't look like a usage page. It should show a percentage and a reset date."
            rest = nil
        } else {
            main = nil
        }
        let retry = unreadable == 0 ? nil : "\(unreadable) picture\(unreadable == 1 ? "" : "s") couldn't be read. "
            + "Try again. A picture in iCloud has to be opened in Photos first."
        let sentences = [main, rest, retry].compactMap { $0 }
        return sentences.isEmpty ? nil : sentences.joined(separator: " ")
    }

    /// "Claude, ChatGPT and Gemini", each tool once.
    private var names: String {
        var names: [String] = []
        for one in saved where !names.contains(one.name) { names.append(one.name) }
        guard names.count > 1 else { return names.first ?? "" }
        return names.dropLast().joined(separator: ", ") + " and " + names.last!
    }
}

// MARK: Pictures

extension DemeterData {

    /// Saves what Demeter is sure about; with any doubt, leaves it in `pending` with the reason. A tool
    /// not on the list yet is added. Read the text of the pictures first, outside the store's lock.
    /// - Parameter accountId: the account the pictures were picked for, if the person started from one.
    public mutating func savePictures(
        _ pictures: [Picture], accountId: String? = nil, now: Date = Date(), zone: TimeZone = .current
    ) -> PicturesOutcome {
        pending.removeAll { Self.allReset($0.windows, now: now, zone: zone) }
        var outcome = PicturesOutcome()
        for picture in pictures {
            if picture.isUnreadable {
                outcome.unreadable += 1
                continue
            }
            // A date still to come is wrong, so the real one is unknown. Clocks may differ a little.
            let capture = picture.capture.flatMap { $0.at > now + 5 * .minute ? nil : $0 }
            guard let read = Self.analyze(picture.lines, capture, now: now, zone: zone) else {
                outcome.notUsage += 1
                continue
            }
            if Self.allReset(read.windows, now: now, zone: zone) {
                outcome.tooOld += 1
                continue
            }
            save(read, capture, accountId: accountId, into: &outcome, now: now, zone: zone)
        }
        return outcome
    }

    /// Clock times on a page are those of the place where the picture was taken. A day without a time
    /// is that same day here.
    private static func analyze(
        _ lines: [OcrLine], _ capture: ScreenImporter.Capture?, now: Date, zone: TimeZone
    ) -> ScreenImporter.Candidate? {
        let takenAt = min(capture?.at ?? now, now)
        // The same clock as here: `zone` also knows when daylight saving changes.
        guard let offset = capture?.offset, offset != zone.secondsFromGMT(for: takenAt), let there = TimeZone(secondsFromGMT: offset)
        else { return ScreenImporter.analyze(lines, capturedAt: takenAt, zone: zone) }

        guard var read = ScreenImporter.analyze(lines, capturedAt: takenAt, zone: there) else { return nil }
        read.windows = read.windows.map { window in
            guard let reset = window.reset, !reset.timeShown else { return window }
            var window = window
            window.reset = ParsedReset(at: zone.sameDay(as: reset.at, offset: offset), timeShown: false)
            return window
        }
        return read
    }

    private static func doubt(about capture: ScreenImporter.Capture?) -> String? {
        guard let capture else {
            return "Couldn't tell when this picture was taken. Save it only if it was new when you added it, "
                + "as Demeter counts its age from then."
        }
        return capture.changedLater ? "This picture was changed after it was taken, so its numbers may be old." : nil
    }

    /// Every limit with a reset has reset since, so the picture says nothing about now. One with no
    /// reset doesn't make it current when its line only says it wasn't used yet.
    static func allReset(_ windows: [ParsedWindow], now: Date, zone: TimeZone) -> Bool {
        windows.contains { $0.reset != nil } && windows.allSatisfy { window in
            window.reset?.hasPassed(now: now, zone: zone) ?? (window.usedPercent == 0 && window.resetText != nil)
        }
    }

    private mutating func save(
        _ read: ScreenImporter.Candidate, _ capture: ScreenImporter.Capture?, accountId: String?,
        into outcome: inout PicturesOutcome, now: Date, zone: TimeZone
    ) {
        let matching = accounts.filter { $0.provider == read.provider }
        let account = matching.first { $0.id == accountId } ?? (matching.count == 1 ? matching[0] : nil)
        let isAmbiguous = account == nil && !matching.isEmpty
        let doubts = [
            read.needsReviewBecause, Self.doubt(about: capture),
            isAmbiguous ? "You have more than one \(matching[0].provider.displayLabel) account. Which one is this?" : nil,
        ].compactMap { $0 }

        guard doubts.isEmpty, let provider = read.provider,
              let target = account?.id ?? addAccount(provider, name: provider.displayLabel, now: now) else {
            let reason = doubts.isEmpty ? "Couldn't tell which tool this is from." : doubts.joined(separator: " ")
            queue(read, isDateKnown: capture != nil, reason: reason, into: &outcome)
            return
        }
        let record = applyImport(
            read.windows, to: target, observedAt: read.observedAt, source: .screenshot, confirmation: .unreviewed, now: now, zone: zone
        )
        if let record {
            // The name is read again: saving real numbers renames an example.
            let name = self.account(target)?.nickname ?? provider.displayLabel
            outcome.saved.append(.init(importId: record.id, accountId: target, name: name, isNew: account == nil))
        } else {
            outcome.alreadyKnown += 1
        }
    }

    private mutating func queue(_ read: ScreenImporter.Candidate, isDateKnown: Bool, reason: String, into outcome: inout PicturesOutcome) {
        let windows = ScreenImporter.forReview(read.windows).map { window in
            var window = window
            if let reset = window.reset { window.reset = ParsedReset(at: reset.at.wholeSeconds, timeShown: reset.timeShown) }
            return window
        }
        // Nothing a person could check or save: like any other picture.
        if windows.isEmpty {
            outcome.notUsage += 1
            return
        }
        let readAt = read.observedAt.wholeSeconds
        // The same picture read twice waits once.
        let waiting = pending.first { $0.provider == read.provider && $0.readAt == readAt && $0.windows == windows }
        pending.removeAll { $0.id == waiting?.id }
        pending.append(PendingImport(
            id: waiting?.id ?? UUID().uuidString, provider: read.provider, readAt: readAt, isDateKnown: isDateKnown,
            windows: windows, reason: reason
        ))
        outcome.needReview += 1
    }
}

// MARK: Pictures waiting for a look

extension DemeterData {

    public enum ReviewTarget: Equatable, Sendable {
        case account(id: String)
        case newAccount(Provider)
    }

    public enum ReviewOutcome: Equatable, Sendable {
        case applied(ImportRecord)
        /// Every limit already had these numbers or newer ones; the picture no longer waits.
        case nothingNewer
        /// There are already `maxAccountsPerProvider` of this tool; the picture still waits.
        case accountLimit
        /// Already saved or discarded, or nothing was read to save.
        case gone
    }

    /// The pictures waiting for a look, with only what still counts: limits that have reset since are
    /// left out, and so is a picture with nothing else on it.
    public func waiting(now: Date, zone: TimeZone = .current) -> [PendingImport] {
        pending.filter { !Self.allReset($0.windows, now: now, zone: zone) }.map { picture in
            var picture = picture
            picture.windows.removeAll { $0.reset?.hasPassed(now: now, zone: zone) ?? false }
            return picture
        }
    }

    /// Saves a waiting picture's numbers, as the person confirmed them.
    public mutating func applyPending(
        _ id: String, to target: ReviewTarget, now: Date = Date(), zone: TimeZone = .current
    ) -> ReviewOutcome {
        guard let waiting = self.waiting(now: now, zone: zone).first(where: { $0.id == id }), !waiting.windows.isEmpty else { return .gone }
        let accountId: String
        switch target {
        case .account(let id): accountId = id
        case .newAccount(let provider):
            guard let added = addAccount(provider, name: provider.displayLabel, now: now) else { return .accountLimit }
            accountId = added
        }
        pending.removeAll { $0.id == id }
        let record = applyImport(
            waiting.windows, to: accountId, observedAt: waiting.readAt, source: .screenshot,
            confirmation: .individuallyConfirmed, now: now, zone: zone
        )
        if let record { return .applied(record) }
        log("A screenshot changed nothing: these numbers, or newer ones, were already saved.", accountId: accountId, now: now)
        return .nothingNewer
    }

    public mutating func discardPending(_ id: String, now: Date = Date()) {
        pending.removeAll { $0.id == id }
        log("A screenshot waiting for a look was discarded.", now: now)
    }
}

// MARK: Saving several limits at once

extension DemeterData {

    /// Saves limits read from text the person pasted and confirmed. Nil when nothing was new.
    @discardableResult
    public mutating func savePasted(
        _ windows: [ParsedWindow], to accountId: String, now: Date = Date(), zone: TimeZone = .current
    ) -> ImportRecord? {
        applyImport(windows, to: accountId, observedAt: now, source: .paste, confirmation: .bulkConfirmed, now: now, zone: zone)
    }

    /// Limits match existing ones by label, or the one the person typed in or the Mac named; any other
    /// becomes a new limit. One with a newer number is left alone: an old picture never replaces a
    /// fresher number. Nil when nothing was written.
    mutating func applyImport(
        _ windows: [ParsedWindow], to accountId: String, observedAt: Date,
        source: SourceType, confirmation: ConfirmationState, now: Date, zone: TimeZone
    ) -> ImportRecord? {
        // An example's made-up numbers never count as newer than a real picture.
        let existing = latestReadings.filter { $0.window.accountId == accountId && !$0.isSample }.map { $0.window(in: zone) }
        var rowIds: [Int] = []
        var summary: [String] = []
        for parsed in windows {
            let match = existing.first { $0.label.lowercased() == parsed.label.lowercased() }
                ?? Self.unnamed(parsed, on: windows, among: existing) ?? limitFromMac(parsed, on: windows, among: existing)
            if let match, match.observedAt > observedAt
                || ImportEvidence.isRepeat(match, observedAt: observedAt, capacity: parsed.capacity, resetAt: parsed.reset?.at) { continue }
            let window = UsageWindow(
                id: match?.id ?? UUID().uuidString, accountId: accountId, label: parsed.label,
                // A limit already tracked keeps its kind: a guess from a label must not turn the
                // person's 5-hour limit into a weekly one.
                kind: match?.kind ?? parsed.kind, capacity: parsed.capacity,
                resetAt: parsed.reset?.at, resetTimeShown: parsed.reset?.timeShown ?? true,
                windowDuration: match?.windowDuration ?? parsed.kind.defaultDuration,
                observedAt: observedAt, source: source, confirmation: confirmation
            )
            rowIds.append(addReading(window, now: now, zone: zone))
            summary.append(Self.summary(of: window))
        }
        guard !rowIds.isEmpty else { return nil }
        let record = ImportRecord(
            id: UUID().uuidString, createdAt: now.wholeSeconds, accountId: accountId,
            summary: summary.joined(separator: " · "), rowIds: rowIds
        )
        imports.append(record)
        log("Updated from \(source == .paste ? "text you pasted" : "your screenshot"): \(record.summary).", accountId: accountId, now: now)
        return record
    }

    /// "Weekly limit", typed in, is the page's "Weekly usage limit" or "All models": the tool's only
    /// limit of that kind, still under its usual name. Nil when the page leaves a choice.
    private static func unnamed(_ parsed: ParsedWindow, on page: [ParsedWindow], among existing: [UsageWindow]) -> UsageWindow? {
        let own = existing.filter { $0.kind == parsed.kind }
        let main = page.filter { $0.kind == parsed.kind && Ranking.mainName.matches($0.label) }
        guard main.count == 1, main[0].label == parsed.label, own.count == 1 else { return nil }
        // Pages call the same 5-hour limit "Current session" or "5-hour limit".
        let isRenamed = parsed.kind == .session && Ranking.mainName.matches(own[0].label)
        let isTypedIn = own[0].source != .screenshot && own[0].label == parsed.kind.usualName
        return isRenamed || isTypedIn ? own[0] : nil
    }

    static func summary(of window: UsageWindow) -> String {
        switch window.capacity {
        case .known(let percent): "\(window.label) \(percent)% left"
        case .exhausted: "\(window.label) used up"
        case .unknown: window.label
        }
    }
}
