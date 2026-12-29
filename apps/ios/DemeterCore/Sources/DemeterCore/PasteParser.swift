import Foundation

/// Reads the copied text of one limit into the type-it-in page. What it can't read stays nil, for
/// the person to fill in.
public enum PasteParser {

    public struct Result: Equatable, Sendable {
        public let percent: Int?
        /// Whether `percent` is what is left, not what is used; nil when the text doesn't say.
        public let isLeft: Bool?
        public let reset: ParsedReset?
        public let kind: WindowKind?
    }

    private static let percent = Pattern(UsageScreenParser.percentNumber + #"\s?%\s*(?:(remaining|left)|(used|consumed))?"#)
    private static let fiveHour = Pattern(#"\b5[\s-]?hour"#)

    public static func parse(_ text: String, now: Date, zone: TimeZone = .current) -> Result {
        let amounts = percent.all(text)
        let left = amounts.first { $0.groups[2] != nil }
        let used = amounts.first { $0.groups[3] != nil }
        let reset = text.components(separatedBy: .newlines).lazy.compactMap { line in
            line.range(of: "reset", options: .caseInsensitive)
                .flatMap { UsageScreenParser.typedReset(String(line[$0.lowerBound...]), now: now, zone: zone) }
        }.first
        return Result(
            percent: (left ?? used ?? amounts.first)?.groups[1].flatMap(UsageScreenParser.wholePercent),
            isLeft: left != nil ? true : used != nil ? false : nil,
            reset: reset,
            kind: kind(of: text)
        )
    }

    private static func kind(of text: String) -> WindowKind? {
        if text.has("week") { return .weekly }
        if text.has("session") || fiveHour.matches(text) { return .session }
        if text.has("month") { return .monthly }
        return text.has("credit") ? .credits : nil
    }
}
