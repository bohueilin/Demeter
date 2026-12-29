import Foundation

/// A regular expression that can be shared between threads, which Swift's own `Regex` cannot.
/// It is also the engine Android uses, so the patterns behave the same in both apps.
struct Pattern: Sendable {
    struct Match {
        let start: String.Index
        /// The whole match, then each group; nil for a group that took no part.
        let groups: [String?]
    }

    private let regex: NSRegularExpression

    init(_ pattern: String, ignoreCase: Bool = true) {
        // Every pattern is a constant in this package, so a bad one fails the tests at once.
        regex = try! NSRegularExpression(pattern: pattern, options: ignoreCase ? .caseInsensitive : [])
    }

    func matches(_ text: String) -> Bool { first(text) != nil }

    func first(_ text: String) -> Match? {
        regex.firstMatch(in: text, range: NSRange(text.startIndex..., in: text)).map { match($0, in: text) }
    }

    func all(_ text: String) -> [Match] {
        regex.matches(in: text, range: NSRange(text.startIndex..., in: text)).map { match($0, in: text) }
    }

    func replacing(in text: String, with template: String) -> String {
        regex.stringByReplacingMatches(in: text, range: NSRange(text.startIndex..., in: text), withTemplate: template)
    }

    private func match(_ result: NSTextCheckingResult, in text: String) -> Match {
        let groups = (0..<result.numberOfRanges).map { i in
            Range(result.range(at: i), in: text).map { String(text[$0]) }
        }
        return Match(start: Range(result.range, in: text)?.lowerBound ?? text.startIndex, groups: groups)
    }
}

extension String {
    func has(_ words: String) -> Bool { range(of: words, options: .caseInsensitive) != nil }

    var trimmed: String { trimmingCharacters(in: .whitespacesAndNewlines) }
}
