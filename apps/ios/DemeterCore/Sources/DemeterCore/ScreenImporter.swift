import Foundation

/// Turns the text of one picture into numbers to save. Saving a wrong number by itself is the worst
/// outcome, so any doubt becomes a reason for the person to look.
public enum ScreenImporter {

    public struct Candidate: Equatable, Sendable {
        public let provider: Provider?
        public internal(set) var windows: [ParsedWindow]
        /// Nil when this may be saved without asking; otherwise why the person should look first.
        public let needsReviewBecause: String?
        /// When the numbers were true: the capture time, less any "Updated 40 min ago" shown.
        public let observedAt: Date
    }

    /// When a picture was taken, and whether its file was saved over well after that.
    public struct Capture: Equatable, Sendable {
        public let at: Date
        public let changedLater: Bool
        /// Seconds the clock was ahead of GMT where it was taken, if the picture says.
        public let offset: Int?

        public init(at: Date, changedLater: Bool = false, offset: Int? = nil) {
            self.at = at
            self.changedLater = changedLater
            self.offset = offset
        }
    }

    private static let updated = Pattern(#"^\s*(?:last\s+)?updated\b"#)
    // At most four digits: no real page is 10,000 days old. A longer number reads as an unknown age.
    private static let screenAge = Pattern(
        #"^\s*(?:last\s+)?updated:?\s+(?:just now|less than a minute ago|"# +
            #"(?:about\s+)?(\d{1,4})\s*(m|mins?|minutes?|h|hrs?|hours?|d|days?)\s+ago)\b"#
    )
    private static let daysOnly = Pattern(#"\bin\s+\d+\s*(?:days?|d)\b"#)
    /// How a provider words a reset line: "Resets Tue 10:59 AM", "Expires 8/11", "You haven't used Fable yet".
    private static let resetPhrase = Pattern(#"^(?:resets?|full reset|expires?|you\s+haven.?t\s+used)\b"#)
    /// "Screenshot_20261130-101500_Chrome.png", "Screenshot 2026-11-30 10-15-00.png"
    private static let nameTime = Pattern(#"(\d{4})-?(\d{2})-?(\d{2})[-_ ](\d{2})-?(\d{2})-?(\d{2})"#)
    /// "5 hour usage limit", "5h limit": the limit's own length in its label.
    private static let labelHours = Pattern(#"\b(\d{1,2})[\s-]*(?:hours?|hrs?|h)\b"#)

    /// Dates a picture. The time in its name wins, as its modified time moves whenever an editor
    /// saves over it, and "in 58 min" must never count from the edit.
    public static func capture(name: String, modified: Date, zone: TimeZone = .current) -> Capture {
        let at = namedTime(name, zone: zone) ?? modified
        // Saving a screenshot takes moments; a file saved over later than this was edited.
        return Capture(at: at, changedLater: abs(modified.timeIntervalSince(at)) > 5 * .minute)
    }

    /// The time a file name says the picture was taken, if it does. Pixel cameras ("PXL_") use UTC.
    public static func namedTime(_ name: String, zone: TimeZone = .current) -> Date? {
        guard let numbers = nameTime.first(name)?.groups.dropFirst().compactMap({ $0.flatMap { Int($0) } }), numbers.count == 6,
              (0...23).contains(numbers[3]), (0...59).contains(numbers[4]), (0...59).contains(numbers[5]) else { return nil }
        let zone = name.hasPrefix("PXL_") ? TimeZone.gmt : zone
        guard let day = zone.startOfDay(year: numbers[0], month: numbers[1], day: numbers[2]) else { return nil }
        return zone.moment(onDayOf: day, minute: numbers[3] * 60 + numbers[4]) + TimeInterval(numbers[5])
    }

    /// Nil when the picture is not a usage page: nothing should be kept of it.
    /// - Parameter capturedAt: when the picture was taken, not when it is read.
    public static func analyze(_ lines: [OcrLine], capturedAt: Date, zone: TimeZone = .current) -> Candidate? {
        let screen = ScreenClassifier.classify(lines)
        guard screen.isUsageScreen else { return nil }
        let age = shownAge(lines)
        let observedAt = capturedAt - (age ?? 0)
        let windows = UsageScreenParser.parse(lines, now: observedAt, zone: zone)
        let reason = age == nil
            ? "Couldn't tell how old these numbers are."
            : screenDoubt(screen, windows) ?? windows.lazy.compactMap {
                doubt(about: $0, capturedAt: capturedAt, observedAt: observedAt, zone: zone)
            }.first
        return Candidate(provider: screen.provider, windows: windows, needsReviewBecause: reason, observedAt: observedAt)
    }

    /// How old the page says its numbers are: 0 when it says nothing, nil when it can't be read.
    private static func shownAge(_ lines: [OcrLine]) -> TimeInterval? {
        guard let line = lines.first(where: { updated.matches($0.text) }) else { return 0 }
        guard let found = screenAge.first(line.text) else { return nil }
        guard let number = found.groups[1].flatMap({ Int($0) }) else { return 0 } // "just now"
        return switch found.groups[2]?.lowercased().first {
        case "h": TimeInterval(number) * .hour
        case "d": TimeInterval(number) * .day
        default: TimeInterval(number) * .minute
        }
    }

    private static func screenDoubt(_ screen: ScreenClassifier.Result, _ windows: [ParsedWindow]) -> String? {
        guard let provider = screen.provider else { return "Couldn't tell which tool this is from." }
        if screen.confidence != .high { return "This looks like \(provider.displayLabel), but Demeter isn't sure." }
        if windows.isEmpty { return "Couldn't read any limits in this picture." }
        // Checked before any reason names a row: the reason is saved, so it must never quote a
        // sentence from the picture.
        if !windows.allSatisfy({ isRowLabel($0.label) }) { return "Some of the text didn't read like a limit." }
        let labels = windows.map { $0.label.lowercased() }
        let repeated = windows.first { window in labels.filter { $0 == window.label.lowercased() }.count > 1 }
        return repeated.map { "Two limits are both called \($0.label)." }
    }

    private static func doubt(about window: ParsedWindow, capturedAt: Date, observedAt: Date, zone: TimeZone) -> String? {
        let label = window.label
        guard let used = window.usedPercent else { return "No percentage shown for \(label)." }
        if !window.saysUsedOrLeft { return "Couldn't tell whether the \(used)% for \(label) is used or left." }
        guard let reset = window.reset else {
            // "You haven't used Fable yet" has no reset to read; "Resets Thu 3:0O PM" does.
            return window.resetText?.has("reset") == true ? "Couldn't read the reset time for \(label)." : nil
        }
        // "In 2 days" may be rounded either way, unlike a bare date, which is that day for sure.
        if !reset.timeShown, let text = window.resetText, daysOnly.matches(text) {
            return "The screen only said roughly when \(label) resets."
        }
        if reset.at <= capturedAt {
            return !reset.timeShown && zone.days(from: capturedAt, to: reset.at) == 0
                ? "\(label) resets today, but the screen didn't show the time."
                : "The reset time for \(label) had already passed when this screenshot was taken."
        }
        if let furthest = furthestReset(window), reset.at > observedAt + furthest {
            return "The reset date for \(label) looks too far away to be right."
        }
        return nil
    }

    /// A weekly reset weeks away is a misread date ("Jun" for "Jul"). A row that names its own span
    /// ("5 hour usage limit") can't reset later than that: a time the page had already passed rolls to
    /// tomorrow, and its number is last cycle's.
    private static func furthestReset(_ window: ParsedWindow) -> TimeInterval? {
        if let hours = labelHours.first(window.label)?.groups[1].flatMap({ Int($0) }) { return TimeInterval(hours + 1) * .hour }
        return window.kind.defaultDuration.map { $0 + .day }
    }

    /// What may be kept while a picture waits for a look: numbers, never a line of someone's chat. A
    /// row whose label reads like a sentence is dropped; a reset line is kept only if it reads like one.
    static func forReview(_ windows: [ParsedWindow]) -> [ParsedWindow] {
        windows.filter { isRowLabel($0.label) }.map {
            var kept = $0
            if let text = $0.resetText, !isResetPhrase(text) { kept.resetText = nil }
            return kept
        }
    }

    /// Real labels are a few words, with few digits ("Opus 4.5", "Full reset · Aug 11"). More digits
    /// are a card, account or phone number from someone else's screen.
    private static func isRowLabel(_ label: String) -> Bool {
        label.split(separator: " ").filter { $0.contains(where: \.isLetter) }.count <= 4
            && label.filter(\.isNumber).count <= 3
    }

    private static func isResetPhrase(_ text: String) -> Bool {
        resetPhrase.matches(text.trimmed) && text.split(whereSeparator: \.isWhitespace).count <= 6
    }
}
