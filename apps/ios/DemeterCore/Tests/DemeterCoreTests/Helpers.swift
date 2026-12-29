import Foundation
@testable import DemeterCore

func at(_ iso: String) -> Date { try! Date(iso, strategy: .iso8601) }
func epoch(_ seconds: Double) -> Date { Date(timeIntervalSince1970: seconds) }
func timeZone(_ name: String) -> TimeZone { TimeZone(identifier: name)! }

func days(_ n: Double) -> TimeInterval { n * .day }
func hours(_ n: Double) -> TimeInterval { n * .hour }
func minutes(_ n: Double) -> TimeInterval { n * .minute }

extension Collection {
    /// The only element.
    var single: Element {
        precondition(count == 1, "expected one element, found \(count)")
        return first!
    }
}

extension UsageWindow {
    func with(_ change: (inout UsageWindow) -> Void) -> UsageWindow {
        var copy = self
        change(&copy)
        return copy
    }
}

extension ParsedWindow {
    var resetAt: Date? { reset?.at }
    var resetTimeShown: Bool { reset?.timeShown ?? true }
}

extension [OcrLine] {
    /// The same page with every line that starts with `text` read as `other`.
    func replacing(_ text: String, with other: OcrLine) -> [OcrLine] {
        map { $0.text.hasPrefix(text) ? other : $0 }
    }
}
