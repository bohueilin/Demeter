import Foundation

/// Decides whether a picture shows a provider's usage page, and whose.
///
/// A usage page shows a percentage marked "used", "left" or "remaining" plus some reset or limit
/// wording. Demeter's own screens never count: they show Demeter's numbers, not the provider's.
///
/// Evidence is scored per app: its own name or model names count 3, a phrase only its usage page
/// uses counts 2, and a phrase several apps share ("Weekly limit") counts 1. A line adds at most one
/// signal per app, and every signal it matches is then used up, so repeating words is not more
/// evidence.
///
/// High confidence needs a usage page, specific (2- or 3-point) signals worth 4 or more for one app
/// including one of its usage-page phrases, and no specific signal for any other app. Names alone
/// are never enough: other apps that resell Claude list "Claude Opus" too.
enum ScreenClassifier {

    enum Confidence { case high, low }

    struct Result {
        /// The best guess; nil on a tie.
        let provider: Provider?
        let confidence: Confidence
        let isUsageScreen: Bool
        /// What was found, in plain words, for debugging.
        let signals: [String]
    }

    private struct Signal: Sendable {
        let provider: Provider
        let weight: Int
        let name: String
        let pattern: Pattern

        init(_ provider: Provider, _ weight: Int, _ name: String, _ pattern: String) {
            self.provider = provider
            self.weight = weight
            self.name = name
            self.pattern = Pattern(pattern)
        }
    }

    private static let signals = [
        Signal(.anthropic, 3, "claude", #"\bclaude\b"#),
        Signal(.anthropic, 3, "fable", #"\bfable\b"#),
        Signal(.anthropic, 3, "opus", #"\bopus\b"#),
        Signal(.anthropic, 3, "sonnet", #"\bsonnet\b"#),
        Signal(.anthropic, 2, "current session", #"\bcurrent session\b"#),
        Signal(.anthropic, 2, "all models", #"\ball models\b"#),
        Signal(.anthropic, 2, "plan usage limits", #"\bplan usage limits\b"#),
        Signal(.anthropic, 2, "Max plan tier", #"\bmax\s*\((?:5|20)x\)"#),
        Signal(.openai, 3, "chatgpt", #"\bchatgpt\b"#),
        Signal(.openai, 3, "codex", #"\bcodex\b"#),
        Signal(.openai, 3, "openai", #"\bopenai\b"#),
        Signal(.openai, 2, "5 hour usage limit", #"\b5[\s-]*(?:hours?|hrs?|h)\s+usage limit\b"#),
        Signal(.openai, 2, "weekly usage limit", #"\bweekly usage limit\b"#),
        Signal(.openai, 2, "usage limit resets", #"\busage limit resets\b"#),
        Signal(.openai, 2, "full reset", #"\bfull reset\b"#),
        Signal(.google, 3, "gemini", #"\bgemini\b"#),
        Signal(.google, 3, "google ai pro/ultra", #"\bgoogle\s+ai\s+(?:pro|ultra)\b"#),
        Signal(.google, 2, "ai pro/ultra", #"\bai\s+(?:pro|ultra)\b"#),
        Signal(.google, 2, "current usage", #"\bcurrent usage\b"#),
        Signal(.google, 2, "updated … ago", #"^updated\s+(?:just now|\d+\s*(?:mins?|minutes?)\s+ago)\b"#),
        Signal(.perplexity, 3, "perplexity", #"\bperplexity\b"#),
        Signal(.perplexity, 2, "included in pro", #"\bincluded in pro\b"#),
        Signal(.perplexity, 2, "computer usage", #"\bcomputer usage\b|^computer$"#),
        Signal(.perplexity, 2, "comet", #"\bcomet\b"#),
        Signal(.perplexity, 2, "pro search", #"\bpro search(?:es)?\b"#),
        Signal(.perplexity, 2, "research queries", #"\bresearch queries\b"#),
        Signal(.muse, 3, "muse", #"\bmuse\b"#),
        Signal(.muse, 3, "meta ai", #"\bmeta ai\b"#),
        Signal(.muse, 2, "muse tokens", #"\bmuse tokens\b"#),
        // Its Settings screen shows the usage row but never the app's name; these entries are its own.
        Signal(.muse, 2, "secure credentials store", #"^secure credentials store$"#),
        Signal(.muse, 2, "messaging channels", #"^messaging channels$"#),
        Signal(.muse, 2, "voice and avatar", #"^voice and avatar$"#),
        Signal(.muse, 2, "additional tokens", #"\badditional tokens\b"#),
        Signal(.google, 1, "weekly limit", #"\bweekly limit\b"#),
        Signal(.perplexity, 1, "weekly limit", #"\bweekly limit\b"#),
        Signal(.muse, 1, "weekly limit", #"\bweekly limit\b"#),
    ]

    private static let usageFigure = Pattern(#"\b\d{1,3}\s*%\s*(?:used|left|remaining)\b"#)
    private static let resetOrLimit = Pattern(
        #"\bresets?\b|\b(?:usage|weekly|daily|monthly|session|\d+[\s-]*hours?)\s+(?:usage\s+)?limits?\b"#
    )
    /// Words only Demeter's own pages, widgets and reminders show, on a phone of either kind. Each of
    /// them that has a number has at least one of these: read back in, an old number would pass for a
    /// new one.
    private static let demeterOwn = Pattern(
        #"\w{2,}.*\bdemeter\b|\bdemeter\b.*\w{2,}|^use (?:.+ )?next$|^check .+ first$|\b(?:add|update) my numbers\b|\babout \d+% a day until then\b|\bneeds a new number\b|"# +
            // "Screenshot 25 min ago", "Typed in just now": an age, as a Mac names its files "Screenshot 2026-12-28 at…"
            #"\b(?:screenshot|typed in|pasted|from your mac) (?:just now|yesterday|\d+ ?(?:min|h|days?)\b)|\bnumbers from your mac\b|"# +
            // "checked 25 min ago", "checked 9:14 AM", "checked Nov 24"
            #"\bchecked (?:just now|yesterday|[a-z]{3} \d|\d)|"# +
            #"^is this right\b|\bit doesn.?t say\b|^remind me anyway$|^what it would say now$|\bupdated from (?:your|text you)\b|\bupdate (?:partly )?undone\b|"# +
            #"\bnothing (?:else )?to suggest\b|\beverything is used up\b|\bevery tool with a number\b|"# +
            #"^add a reset time$|^next reset: perplexity|^next reset: [^,]*[a-z][^,]*, .*(?:\bin \d|\btoday|\btomorrow)|\bdate unknown\b|"# +
            // A reminder cut short: "ChatGPT: 55% left · resets in 23h", "… · expires today", "You had 72%"
            #": \d{1,3}% left[^\w(]+(?:resets|expires)\b|\byou had(?: \d|$)"#
    )

    static func classify(_ lines: [OcrLine]) -> Result {
        let texts = lines.map(\.text.trimmed).filter { !$0.isEmpty }
        if let own = texts.first(where: demeterOwn.matches) {
            return Result(provider: nil, confidence: .low, isUsageScreen: false, signals: ["Demeter's own screen: \(own)"])
        }
        let figure = texts.first(where: usageFigure.matches)
        let wording = texts.first(where: resetOrLimit.matches)
        let isUsageScreen = figure != nil && wording != nil
        let found = findSignals(texts)

        func score(_ provider: Provider, atLeast minWeight: Int = 1) -> Int {
            found.filter { $0.provider == provider && $0.weight >= minWeight }.map(\.weight).reduce(0, +)
        }
        let best = Provider.allCases.first { p in Provider.allCases.allSatisfy { $0 == p || score($0) < score(p) } }
        let isClear = best.map { best in
            isUsageScreen && score(best, atLeast: 2) >= 4 && found.contains { $0.provider == best && $0.weight == 2 }
                && Provider.allCases.allSatisfy { $0 == best || score($0, atLeast: 2) == 0 }
        } ?? false
        let explanation = [
            figure.map { "usage figure: \($0)" } ?? "no percentage saying used, left or remaining",
            wording.map { "reset or limit wording: \($0)" } ?? "no reset or limit wording",
        ] + found.map { "\($0.provider.displayLabel) +\($0.weight): \($0.name)" }
        return Result(provider: best, confidence: isClear ? .high : .low, isUsageScreen: isUsageScreen, signals: explanation)
    }

    private static func findSignals(_ texts: [String]) -> [Signal] {
        var found: [Signal] = []
        var unused = signals
        for text in texts {
            let hits = unused.filter { $0.pattern.matches(text) }
            unused.removeAll { signal in hits.contains { $0.provider == signal.provider && $0.name == signal.name } }
            for provider in Provider.allCases {
                if let strongest = hits.filter({ $0.provider == provider }).max(by: { $0.weight < $1.weight }) {
                    found.append(strongest)
                }
            }
        }
        return found
    }
}
