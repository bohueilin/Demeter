import Foundation

/// The patterns expect a straight apostrophe ("You haven't used Fable yet"); pages often write a curly one.
private func straightApostrophes(_ text: String) -> String { text.replacingOccurrences(of: "\u{2019}", with: "'") }

/// One line of text read from a picture, and where it stood.
///
/// The origin is the TOP LEFT and y grows downwards, so `top < bottom`. Any unit works (pixels or
/// 0...1), as only distances within one picture are compared, but the lines of one picture must
/// share it. Give one `OcrLine` per line of text: a label and the number beside it are normally two.
///
/// Apple Vision's `boundingBox` is normalized with its origin at the BOTTOM left, so turn it over:
///
///     OcrLine(text, left: box.minX, top: 1 - box.maxY, right: box.maxX, bottom: 1 - box.minY)
public struct OcrLine: Equatable, Sendable {
    public let text: String
    public let left, top, right, bottom: Double

    public init(_ text: String, left: Double, top: Double, right: Double, bottom: Double) {
        self.text = straightApostrophes(text)
        self.left = left
        self.top = top
        self.right = right
        self.bottom = bottom
    }

    var cx: Double { (left + right) / 2 }
    var cy: Double { (top + bottom) / 2 }
    var height: Double { bottom - top }
}

/// One limit as a page showed it.
public struct ParsedWindow: Codable, Equatable, Sendable {
    public internal(set) var label: String
    public internal(set) var kind: WindowKind
    public internal(set) var usedPercent: Int?
    public internal(set) var remainingPercent: Int?
    public internal(set) var reset: ParsedReset?
    /// The page's own words about the reset.
    public internal(set) var resetText: String?
    /// False when nothing beside the number said "used" or "left", so "used" was assumed.
    public internal(set) var saysUsedOrLeft = true

    public var exhausted: Bool { usedPercent.map { $0 >= 100 } ?? false }
    public var capacity: CapacityState {
        if exhausted { return .exhausted }
        return remainingPercent.map { .known(remainingPercent: $0) } ?? .unknown
    }
}

/// When a limit resets, as a page or a person wrote it.
public struct ParsedReset: Codable, Equatable, Sendable {
    public internal(set) var at: Date
    /// False when only a day was given; `at` is then that day's local midnight.
    public internal(set) var timeShown: Bool

    /// A day without a time may mean any moment of that day.
    func hasPassed(now: Date, zone: TimeZone) -> Bool { (timeShown ? at : zone.startOfDay(at, plusDays: 1)) <= now }
}

/// Reads the limits on a provider's usage page: a label on the left, "N% used" on the same row, and
/// the reset line just beneath. Nothing is force-matched: whether a result may be saved without
/// asking is `ScreenImporter`'s decision.
public enum UsageScreenParser {

    private static let namedReset = Pattern(#"^((?:weekly|daily|monthly|session)\s+(?:usage\s+)?limit)\s+resets\b"#)
    /// "62", or "99.5" whole: never just the digits after the point. Read with `wholePercent`.
    static let percentNumber = #"(?<![\d.,])(\d{1,3}(?:[.,]\d+)?)"#
    private static let percent = Pattern(percentNumber + #"\s*%"#)
    private static let splitAmount = Pattern(#"(\d\s?%)\s+(?=(?:used|remaining|left)\b)"#)
    private static let usedHint = Pattern(#"%\s*u"#)
    private static let leftHint = Pattern(#"%\s*(r|l)"#)
    private static let barePercent = Pattern(#"^\s*\d{1,3}\s?%\s*$"#)
    private static let statusBar = Pattern(#"^\s*\d{1,2}:\d{2}\b"#)
    /// "Updated 3 min ago" says how fresh the page is; it is never a row.
    private static let updated = Pattern(#"^\s*(last\s+)?updated\b"#)
    private static let planTier = Pattern(#"\(\d+x\)"#, ignoreCase: false) // "Max (20x)"
    private static let monthSlashDay = Pattern(#"\b(\d{1,2})/(\d{1,2})\b"#) // ChatGPT's "Expires 8/11"
    /// "5 hour", "5-hour", "5h": a span of hours, never part of a model name like "GPT-4o".
    private static let hourSpan = Pattern(#"\b\d+[\s-]*(?:hours?|hrs?|h)\b"#)

    // MARK: Pictures

    /// - Parameter now: when the page's numbers were true, not when the picture is read: "in 58 min"
    ///   counts from it, and a date without a year takes the year nearest it.
    public static func parse(_ lines: [OcrLine], now: Date, zone: TimeZone = .current) -> [ParsedWindow] {
        let content = lines.filter { !isIgnored($0.text) }
        // "85%" on the clock's row is the battery, not a limit.
        let clock = lines.filter { statusBar.matches($0.text) }.min { $0.cy < $1.cy }
        let amounts = content.filter { line in
            let isBattery = barePercent.matches(line.text) && clock.map { abs($0.cy - line.cy) < line.height } == true
            return percent.matches(line.text) && !isBattery
        }.sorted { $0.cy < $1.cy }
        guard !amounts.isEmpty else { return [] }

        let heights = content.map(\.height).filter { $0 > 0 }
        let lineHeight = heights.isEmpty ? 40 : heights.reduce(0, +) / Double(heights.count)

        var result: [ParsedWindow] = []
        for (i, amount) in amounts.enumerated() {
            // No label near this percentage: it is noise, not a limit.
            guard let found = percent.first(amount.text), let number = found.groups[1].flatMap(wholePercent),
                  let nearby = label(for: amount, numberAt: found.start, in: content, lineHeight: lineHeight) else { continue }
            let nextRow = i + 1 < amounts.count ? amounts[i + 1].cy : .infinity
            // The reset line beneath this row, but above the next one.
            let resetText = content
                .filter { $0.cy > amount.cy - lineHeight * 0.4 && $0.cy < nextRow - lineHeight * 0.4 }
                .filter { isResetLine($0.text) || isUnusedLine($0.text) }
                .min { $0.cy < $1.cy }?.text.trimmed

            // "used" and nothing both mean used; "remaining" and "left" are taken as they are.
            let saysUsed = usedHint.matches(amount.text)
            let saysLeft = leftHint.matches(amount.text)
            let used = saysUsed || !saysLeft ? number : 100 - number
            // Muse: "Free plan | 24% used" over "Weekly limit resets on Dec 24". The reset line names
            // the limit; what sits beside the number is only the plan.
            let label = resetText.flatMap { namedReset.first($0)?.groups[1] } ?? nearby
            result.append(ParsedWindow(
                label: label, kind: kind(for: label), usedPercent: used, remainingPercent: 100 - used,
                reset: resetText.flatMap { ResetReader.read($0, now: now, zone: zone) }, resetText: resetText,
                saysUsedOrLeft: saysUsed || saysLeft
            ))
        }
        return result + fullResets(content, now: now, zone: zone)
    }

    /// The status bar, the page's title, section headers and blank lines. "Weekly limits" is Claude's
    /// header; the singular "Weekly limit" is a row on Gemini, so it stays.
    private static func isIgnored(_ line: String) -> Bool {
        let text = line.trimmed
        return text.isEmpty || ["usage", "weekly limits"].contains(text.lowercased())
            || statusBar.matches(text) || updated.matches(text) || isChrome(text)
    }

    /// The best label for an amount: words before the number on its own line, else the nearest line
    /// on the same row (to the left first), else the nearest one just above.
    private static func label(
        for amount: OcrLine, numberAt start: String.Index, in content: [OcrLine], lineHeight: Double
    ) -> String? {
        let inline = amount.text[..<start].description.trimmed
        if isUsableLabel(inline) { return inline }

        let candidates = content.filter { !percent.matches($0.text) && isUsableLabel($0.text.trimmed) }
        func distance(_ line: OcrLine) -> Double { abs(line.cy - amount.cy) + (line.cx < amount.cx ? 0 : 1000) }
        let sameRow = candidates
            .filter { abs($0.cy - amount.cy) < lineHeight * 1.1 }
            .min { distance($0) < distance($1) }
        let above = candidates
            .filter { $0.cy < amount.cy && amount.cy - $0.cy < lineHeight * 2.5 }
            .max { $0.cy < $1.cy }
        return (sameRow ?? above)?.text.trimmed
    }

    /// A real label has words. Three letters or more rejects icons read as text (":D" as "D)").
    private static func isUsableLabel(_ text: String) -> Bool {
        text.filter(\.isLetter).count >= 3 && !isResetLine(text) && !isUnusedLine(text) && !isHeaderLine(text) && !isChrome(text)
    }

    /// ChatGPT's separate "Usage limit resets" list: extra full resets, each good until a date. They
    /// add to the weekly limit, so each is a limit of its own with a date and no percentage.
    private static func fullResets(_ content: [OcrLine], now: Date, zone: TimeZone) -> [ParsedWindow] {
        let dates = content
            .filter { isResetLine($0.text) || $0.text.has("expire") }
            .compactMap { line -> Date? in
                guard let found = monthSlashDay.first(line.text), let month = found.groups[1].flatMap({ Int($0) }),
                      let day = found.groups[2].flatMap({ Int($0) }) else { return nil }
                return ResetReader.nearestDay(month: month, day: day, year: nil, minute: 0, now: now, zone: zone)
            }
        return Set(dates).sorted().map { date in
            let day = zone.format(date, "MMM d")
            return ParsedWindow(
                label: "Full reset · \(day)", kind: .custom, usedPercent: nil, remainingPercent: nil,
                reset: ParsedReset(at: date, timeShown: false), resetText: "Expires \(day)"
            )
        }
    }

    // MARK: Pasted text

    /// Reads text copied from a usage page, one item per line. Claude puts a limit's reset above its
    /// "N% used"; ChatGPT and Gemini put it below. An amount that doesn't say whether it is used or
    /// left is skipped.
    public static func parseText(_ text: String, now: Date, zone: TimeZone = .current) -> [ParsedWindow] {
        // "62%" and "remaining" may be copied as two lines.
        let lines = splitAmount.replacing(in: straightApostrophes(text), with: "$1 ")
            .components(separatedBy: .newlines).map(\.trimmed).filter { !$0.isEmpty }
        var result: [ParsedWindow] = []
        var label: String?
        var reset: String?
        var justAdded = false // whether the latest amount was kept
        for line in lines {
            if percent.matches(line) {
                justAdded = false
                if let label, var window = pastedAmount(line, label: label) {
                    window.resetText = reset
                    window.reset = reset.flatMap { ResetReader.read($0, now: now, zone: zone) }
                    result.append(window)
                    justAdded = true
                }
                label = nil
                reset = nil
            } else if updated.matches(line) {
                continue
            } else if isResetLine(line) || isUnusedLine(line) || line.has("starts when") {
                if label != nil {
                    reset = line
                } else if justAdded, let last = result.indices.last, result[last].resetText == nil {
                    // After an amount that was left out, the reset is that limit's, not this one's.
                    result[last].resetText = line
                    result[last].reset = ResetReader.read(line, now: now, zone: zone)
                }
            } else if !isHeaderLine(line) {
                label = line
            }
        }
        return result
    }

    private static func pastedAmount(_ line: String, label: String) -> ParsedWindow? {
        let saysUsed = usedHint.matches(line)
        guard saysUsed || leftHint.matches(line),
              let number = percent.first(line)?.groups[1].flatMap(wholePercent) else { return nil }
        let used = saysUsed ? number : 100 - number
        return ParsedWindow(label: label, kind: kind(for: label), usedPercent: used, remainingPercent: 100 - used)
    }

    /// Demeter shows whole percents. Nil for digits of another script, which a pattern also finds.
    static func wholePercent(_ number: String) -> Int? {
        guard let exact = Double(number.replacingOccurrences(of: ",", with: ".")) else { return nil }
        // Only a page that says 100 or 0 means "used up" or "untouched": 99.6 stays 99, and 0.4 is 1.
        return exact > 0 && exact < 100 ? min(max(Int(exact.rounded()), 1), 99) : min(Int(exact), 100)
    }

    /// A reset as a person types or copies it: "Resets in 3 hr 5 min", or just "3 hr 5 min",
    /// "Dec 31", "Thu 1:31 PM". Nil when it can't be read.
    public static func typedReset(_ text: String, now: Date, zone: TimeZone = .current) -> ParsedReset? {
        ResetReader.read(text, now: now, zone: zone) ?? ResetReader.read("in \(text)", now: now, zone: zone)
    }

    // MARK: Kinds of line

    private static func isHeaderLine(_ text: String) -> Bool {
        text.has("learn more") || planTier.matches(text) || text.lowercased().hasSuffix("limits")
    }

    /// A browser's address bar can end up in the picture.
    private static func isChrome(_ text: String) -> Bool {
        text.has("://") || text.has(".com") || text.has("/#") || text.lowercased().hasPrefix("http")
    }

    private static func isResetLine(_ text: String) -> Bool { text.has("reset") }

    private static func isUnusedLine(_ text: String) -> Bool { text.has("haven't used") || text.has("havent used") }

    private static func kind(for label: String) -> WindowKind {
        if label.has("session") { return .session }
        if label.has("week") { return .weekly }
        if label.has("current") { return .session } // Gemini's "Current usage" is its short limit
        if label.has("month") { return .monthly }
        if label.has("credit") { return .credits }
        if hourSpan.matches(label) { return .session } // Codex's "5 hour usage limit"
        return .weekly // "All models" and single models are weekly on Claude
    }
}
